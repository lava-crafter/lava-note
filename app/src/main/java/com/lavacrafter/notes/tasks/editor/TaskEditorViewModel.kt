// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.editor

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.markdown.WebLinks
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class TaskEditorViewModel(
    private val repository: TaskRepository,
    private val drafts: TaskDraftStore,
    private val library: LibraryRepository,
    private val targets: TargetResolvers,
    private val handle: SavedStateHandle,
    choiceSources: List<TargetChoiceSource>,
    val presentations: TargetPresentations,
    recentOpenedNoteIds: Flow<List<Long>> = flowOf(emptyList()),
    appDueReminderLeadMinutes: Flow<Int> = flowOf(DueReminder.DEFAULT_APP_LEAD_MINUTES),
) : ViewModel() {
    val time = repository.time
    val linkPolicy = repository.linkPolicy
    private val _state = MutableStateFlow(TaskEditorUiState())
    val state = _state.asStateFlow()
    private val _events = Channel<TaskEditorEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()
    val folders: StateFlow<List<FolderEntity>> = library.folders.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val notes = library.allNotes.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val recentNoteIds = recentOpenedNoteIds.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    /** The app's due reminder lead, for the editor's "follow settings" choice; null until known. */
    val appDueReminderLead: StateFlow<Int?> = appDueReminderLeadMinutes
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val choices = targetChoices(choiceSources).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private var sessionId = handle.get<String>("editor.sessionId") ?: UUID.randomUUID().toString().also { handle["editor.sessionId"] = it }
    private val initialCreationId = handle.get<String>("editor.creationId") ?: UUID.randomUUID().toString().also { handle["editor.creationId"] = it }
    private var closed = false
    private var targetJob: Job? = null
    private var debounceJob: Job? = null
    private val commits = Mutex()

    companion object {
        // Sessions held by open editors; recovery must never let two editors share one draft.
        private val liveSessions = mutableSetOf<String>()
        /** Snapshot of the draft sessions currently held by open editors. */
        fun liveSessionIds(): Set<String> = synchronized(liveSessions) { liveSessions.toSet() }
    }
    private var owned: String? = null
    /** Moves this editor's claim to [id] (null releases it); false when another editor holds [id]. */
    private fun own(id: String?): Boolean = synchronized(liveSessions) {
        if (id != null && id != owned && !liveSessions.add(id)) return false
        owned?.takeIf { it != id }?.let(liveSessions::remove)
        owned = id
        true
    }

    init {
        own(sessionId)
        operation { load() }
    }
    override fun onCleared() { own(null) }
    /** The host dropped this editor without a leave (its draft is already flushed); free the draft for recovery. */
    fun abandon() {
        closed = true
        debounceJob?.cancel()
        own(null)
    }
    private fun operation(block: suspend () -> Unit) = viewModelScope.launch {
        try { block() } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { _state.value = _state.value.copy(loading = false, error = failure.message ?: "Operation failed") }
    }
    private suspend fun load(recover: Boolean = true) {
        val loadingSessionId = sessionId
        val prefill = handle.get<String>("prefillTargetKind")?.let { kind -> handle.get<String>("prefillTargetId")?.let { ObjectIdentity(kind, it) } }
        val snapshot = repository.snapshot()
        val restored = drafts.load(loadingSessionId) ?: if (recover) drafts.recover(handle["taskId"], handle["boardId"], prefill,
            handle["columnKey"], excluding = liveSessionIds(), library = snapshot)?.takeIf { own(it.sessionId) } else null
        val creationId = handle.get<String>("editor.creationId") ?: initialCreationId
        val taskId = handle.get<String>("taskId") ?: creationId.takeIf { it in snapshot.tasks }
        val recovered = restored?.let {
            if (it.baseline != null && it.value == it.baseline) {
                val latest = TaskEditValues.from(snapshot, requireNotNull(it.taskId), includeDeleted = true)
                it.copy(baseline = latest, value = latest)
            } else it
        }
        val session = recovered ?: run {
            val base = taskId?.let { TaskEditValues.from(snapshot, it, includeDeleted = true) }
            var value = base ?: repository.editorSeed(handle["boardId"], handle["columnKey"])
            if (base == null) {
                val kind = handle.get<String>("prefillTargetKind")
                val targetId = handle.get<String>("prefillTargetId")
                if (kind != null && targetId != null) {
                    val identity = ObjectIdentity(kind, targetId)
                    require(targets.resolve(identity).availability == TargetAvailability.ACTIVE) { "Prefilled target is unavailable" }
                    value = value.copy(links = listOf(EditorLink(target = identity, role = handle["prefillRole"] ?: TaskLinkRoles.DESCRIPTION)))
                }
            }
            TaskEditorSession(loadingSessionId, taskId, creationId, handle["boardId"], handle["columnKey"], base, value,
                revision = handle.get<Long>("editor.revision") ?: 0, prefillTarget = prefill, hasStatus = value.hasStatus(snapshot, null))
        }
        if (closed) { own(null); return }
        if (sessionId != loadingSessionId) return
        sessionId = session.sessionId
        handle["editor.sessionId"] = sessionId
        handle["editor.creationId"] = session.creationId
        handle["editor.revision"] = session.revision
        // Persist a new creation identity before edits, making commit/cleanup recovery idempotent.
        if (session.baseline == null || session.value != session.baseline) drafts.save(session)
        else drafts.clear(sessionId, session.revision)
        if (closed || sessionId != session.sessionId) return
        _state.value = TaskEditorUiState(session = session, snapshot = snapshot, loading = false,
            editing = snapshot.tasks[session.taskId]?.deletedAtUtcMillis == null &&
                (session.taskId == null || session.value != session.baseline || handle.get<Boolean>("editor.editing") == true),
            saveStatus = if (session.baseline == null || session.value != session.baseline) EditorSaveStatus.PENDING else EditorSaveStatus.SAVED)
        refreshTargets()
        // Only a restored draft has edits to commit; an untouched new form must not report INVALID.
        if (restored != null) scheduleSave()
    }
    private fun scheduleSave() {
        debounceJob?.cancel()
        debounceJob = viewModelScope.launch {
            delay(500)
            operation { commits.withLock { commitLatest() } }
        }
    }
    fun edit(transform: (TaskEditValues) -> TaskEditValues) {
        val current = _state.value
        val session = current.session ?: return
        if (closed || current.busy || current.trashed) return
        val value = transform(session.value)
        if (value == session.value) return
        val edited = session.copy(value = value, revision = session.revision + 1,
            hasStatus = current.snapshot?.let { value.hasStatus(it, session) } ?: session.hasStatus)
        handle["editor.revision"] = edited.revision
        handle["editor.editing"] = true
        _state.value = current.copy(session = edited, editing = true, error = null, saveStatus = if (current.conflicts.isEmpty()) EditorSaveStatus.PENDING else EditorSaveStatus.CONFLICT)
        operation { drafts.save(edited) }
        scheduleSave()
        refreshTargets()
    }
    suspend fun flushDraft() {
        try { _state.value.session?.takeIf { !closed }?.let {
            if (_state.value.dirty) drafts.save(it) else drafts.clear(sessionId, it.revision)
        } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { reportFailure(failure) }
    }
    fun reportFailure(failure: Throwable) { _state.value = _state.value.copy(error = failure.message ?: "Operation failed") }
    fun dismissError() { _state.value = _state.value.copy(error = null) }
    fun refresh() {
        if (closed || _state.value.busy) return
        operation {
            val session = _state.value.session ?: return@operation
            val snapshot = repository.snapshot()
            if (_state.value.session?.sessionId != session.sessionId) return@operation
            _state.value = _state.value.copy(snapshot = snapshot)
            refreshTargets()
        }
    }
    private fun refreshTargets() {
        targetJob?.cancel()
        val session = _state.value.session ?: return
        targetJob = operation {
            val formalLinks = repository.snapshot().references.associateBy { it.id }
            val resolved = session.value.links.map { link -> EditorResolvedLink(link,
                if (link.invalidated || link.id?.let { formalLinks[it]?.invalidated } == true)
                    ResolvedTarget(link.target, null, TargetAvailability.MISSING) else targets.resolve(link.target)) }
            if (_state.value.session?.let { it.sessionId == session.sessionId && it.revision == session.revision } == true)
                _state.value = _state.value.copy(resolvedLinks = resolved)
        }
    }
    fun beginEditing() {
        if (closed || _state.value.busy || _state.value.trashed) return
        handle["editor.editing"] = true
        _state.value = _state.value.copy(editing = true)
    }
    fun finishEditing() {
        if (closed || _state.value.busy) return
        debounceJob?.cancel()
        operation {
            commits.withLock {
                commitLatest()
                if (!_state.value.dirty && _state.value.saveStatus == EditorSaveStatus.SAVED) {
                    handle["editor.editing"] = false
                    _state.value = _state.value.copy(editing = false)
                }
            }
        }
    }
    fun performTaskAction(action: TaskDetailAction) {
        if (closed || _state.value.busy) return
        debounceJob?.cancel()
        _state.value = _state.value.copy(busy = true)
        operation {
            try {
                commits.withLock {
                    val restoring = action == TaskDetailAction.Restore
                    val destroying = action == TaskDetailAction.PermanentlyDelete
                    if (!restoring && !destroying) {
                        commitLatest()
                        if (_state.value.dirty) return@withLock
                    }
                    val session = _state.value.session ?: return@withLock
                    val id = session.taskId ?: return@withLock
                    val board = session.boardId?.takeIf { it in repository.snapshot().boards }
                        ?: repository.snapshot().roles.globalBoardId
                    when (action) {
                        TaskDetailAction.Complete -> repository.complete(id)
                        TaskDetailAction.Reopen -> repository.reopen(id)
                        TaskDetailAction.Copy -> repository.copy(id, board)
                        TaskDetailAction.Delete -> repository.delete(setOf(id))
                        TaskDetailAction.Restore -> repository.restore(setOf(id))
                        TaskDetailAction.PermanentlyDelete -> repository.permanentlyDelete(setOf(id))
                        is TaskDetailAction.CreateBoard -> repository.createBoard(action.name, TaskScopes.tags(repository.snapshot().roles.statusGroupId))
                        is TaskDetailAction.Membership -> {
                            require(action.operation is TaskBatchOperation.AddToBoard || action.operation is TaskBatchOperation.RemoveFromBoard || action.operation is TaskBatchOperation.TransferBoard)
                            repository.batch(setOf(id), listOf(action.operation))
                        }
                        is TaskDetailAction.Move -> { require(action.drop.taskId == id); repository.drop(action.drop) }
                    }
                    _events.send(TaskEditorEvent.ActionSucceeded(id, action))
                    if (action == TaskDetailAction.Delete || action == TaskDetailAction.Copy || destroying) {
                        drafts.clear(sessionId, session.revision)
                        execute(EditorAction.Close)
                    } else {
                        val snapshot = repository.snapshot()
                        val formal = TaskEditValues.from(snapshot, id)
                        val keepDraft = restoring && _state.value.dirty
                        val updated = session.copy(baseline = formal, value = if (keepDraft) session.value else formal, revision = session.revision + 1)
                        handle["editor.revision"] = updated.revision
                        _state.value = _state.value.copy(snapshot = snapshot, session = updated, editing = keepDraft,
                            conflicts = emptySet(), error = null, saveStatus = if (keepDraft) EditorSaveStatus.PENDING else EditorSaveStatus.SAVED)
                        if (keepDraft) { drafts.save(updated); scheduleSave() } else drafts.clear(sessionId, updated.revision)
                        refreshTargets()
                    }
                }
            } finally { _state.value = _state.value.copy(busy = false) }
        }
    }
    fun setDueInput(date: LocalDate?, time: LocalTime? = null) = edit {
        it.copy(dueAtUtcMillis = date?.let { day -> this.time.input(day, time) }, dueDateOnly = date != null && time == null,
            dueDateInput = null, dueTimeInput = null)
    }
    fun removeLink(link: EditorLink) = edit { it.copy(links = it.links - link) }
    fun addTarget(identity: ObjectIdentity, role: String, replacing: EditorLink? = null) = operation {
        val editingSessionId = _state.value.session?.sessionId ?: return@operation
        require(linkPolicy.supports(role, identity.kind)) { "Unsupported target for role" }
        require(targets.resolve(identity).availability == TargetAvailability.ACTIVE) { "Target is unavailable" }
        if (closed || _state.value.session?.sessionId != editingSessionId) return@operation
        edit { value ->
            var links = value.links - listOfNotNull(replacing).toSet()
            if (role == TaskLinkRoles.DESCRIPTION) links = links.filterNot { it.role == role }
            val link = EditorLink(target = identity, role = role)
            value.copy(links = if (links.any { it.target == identity && it.role == role }) links else links + link)
        }
    }
    suspend fun createFolder(name: String, parentId: Long?) = library.addFolder(name, parentId)
    fun createLinkedNote(title: String, folderId: Long?, role: String) {
        if (_state.value.busy || closed || _state.value.session == null) return
        _state.value = _state.value.copy(busy = true)
        operation {
            try {
                require(title.isNotBlank()) { "Note title is required" }
                // Once confirmed, a library note lives independently of task save/discard or scope cancellation.
                val identity = withContext(NonCancellable) {
                    val id = library.createNote(title.trim(), folderId)
                    requireNotNull(library.noteIdentity(id)) { "Target is unavailable" }
                }
                _state.value = _state.value.copy(busy = false)
                addTarget(identity, role)
            } finally { _state.value = _state.value.copy(busy = false) }
        }
    }
    suspend fun flushPending() {
        flushDraft()
        commits.withLock { commitLatest() }
    }
    private fun valid(value: TaskEditValues): Boolean = value.title.isNotBlank() &&
        value.reminders.all { it.message.trim().length <= TaskReminder.MAX_MESSAGE_LENGTH } &&
        value.dueReminderLeadMinutes.let { it == null || it == DueReminder.OFF || DueReminder.isValidLead(it) } && runCatching {
        if (value.dueDateInput != null || value.dueTimeInput != null) {
            val date = value.dueDateInput.orEmpty().trim()
            val clock = value.dueTimeInput.orEmpty().trim()
            if (date.isEmpty()) require(clock.isEmpty())
            else { LocalDate.parse(date); if (clock.isNotEmpty()) LocalTime.parse(clock) }
        }
    }.isSuccess

    private suspend fun commitLatest() {
        if (closed || !_state.value.dirty) return
        val session = _state.value.session ?: return
        if (_state.value.conflicts.isNotEmpty()) return
        if (!valid(session.value)) {
            _state.value = _state.value.copy(saveStatus = EditorSaveStatus.INVALID)
            return
        }
        _state.value = _state.value.copy(saving = true, error = null)
        try {
            // The creation identity is durable before Room can accept the first commit.
            drafts.save(session)
            when (val result = repository.saveEditor(session)) {
                is EditorCommit.Conflict -> _state.value = _state.value.copy(conflicts = result.fields, saveStatus = EditorSaveStatus.CONFLICT)
                is EditorCommit.Saved -> {
                    val snapshot = repository.snapshot()
                    val latest = _state.value.session ?: return
                    val value = if (latest.revision == session.revision) result.value else {
                        val merged = TaskEditorMerge.merge(session.value, latest.value, result.value, snapshot).value
                        val dueChanged = latest.value.dueDateInput != session.value.dueDateInput ||
                            latest.value.dueTimeInput != session.value.dueTimeInput ||
                            latest.value.dueAtUtcMillis != session.value.dueAtUtcMillis || latest.value.dueDateOnly != session.value.dueDateOnly
                        merged.copy(
                            dueAtUtcMillis = if (dueChanged) latest.value.dueAtUtcMillis else result.value.dueAtUtcMillis,
                            dueDateOnly = if (dueChanged) latest.value.dueDateOnly else result.value.dueDateOnly,
                            dueDateInput = if (dueChanged) latest.value.dueDateInput else null,
                            dueTimeInput = if (dueChanged) latest.value.dueTimeInput else null,
                            links = merged.links.map { link -> if (link.id != null) link else
                                result.value.links.firstOrNull { it.target == link.target && it.role == link.role } ?: link },
                        )
                    }
                    val saved = latest.copy(taskId = result.taskId, baseline = result.value, value = value, revision = latest.revision + 1)
                    handle["taskId"] = result.taskId
                    handle["editor.revision"] = saved.revision
                    _state.value = _state.value.copy(session = saved, snapshot = snapshot, conflicts = emptySet(),
                        saveStatus = if (value == result.value) EditorSaveStatus.SAVED else EditorSaveStatus.PENDING)
                    if (value == result.value) drafts.clear(sessionId, saved.revision) else drafts.save(saved)
                    _events.send(TaskEditorEvent.Saved(result.taskId))
                    refreshTargets()
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            _state.value = _state.value.copy(error = failure.message ?: "Save failed", saveStatus = EditorSaveStatus.FAILED)
        } finally { _state.value = _state.value.copy(saving = false) }
    }
    private suspend fun blankNew(session: TaskEditorSession): Boolean {
        if (session.taskId != null || session.baseline != null) return false
        return try { session.value.copy(title = session.value.title.trim()) == repository.editorSeed(session.boardId, session.columnKey) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { false }
    }

    fun requestLeave(action: EditorAction) {
        if (_state.value.busy || closed) return
        debounceJob?.cancel()
        _state.value = _state.value.copy(busy = true)
        operation {
            try {
                commits.withLock {
                    val session = _state.value.session
                    if (session != null) {
                        drafts.save(session)
                        if (blankNew(session)) drafts.clear(sessionId, session.revision)
                        else {
                            commitLatest()
                            if (_state.value.dirty) {
                                drafts.save(requireNotNull(_state.value.session))
                                _events.send(TaskEditorEvent.DraftRetained)
                            } else _state.value.session?.let { drafts.clear(sessionId, it.revision) }
                        }
                    }
                    execute(action)
                }
            } finally { _state.value = _state.value.copy(busy = false) }
        }
    }
    private suspend fun execute(action: EditorAction) {
        when (action) {
            EditorAction.Close -> {
                closed = true
                // Closed editors can linger in a route's store; let a later editor recover the retained draft.
                own(null)
                _events.send(TaskEditorEvent.Closed)
            }
            is EditorAction.OpenTarget -> {
                require(!action.link.invalidated) { "Reference is invalidated" }
                val reference = action.link.id?.let { id ->
                    requireNotNull(repository.snapshot().references.firstOrNull { it.id == id &&
                        it.source == ObjectIdentity(ObjectKinds.TASK, _state.value.session?.taskId.orEmpty()) }) { "Reference no longer exists" }
                }
                require(reference == null || (!reference.invalidated && reference.target == action.link.target && reference.role == action.link.role)) { "Reference has changed or is invalidated" }
                val resolved = if (reference == null) targets.resolve(action.link.target) else targets.resolve(reference)
                require(resolved.availability == TargetAvailability.ACTIVE) { "Target is unavailable" }
                _events.send(TaskEditorEvent.OpenTarget(resolved))
            }
            is EditorAction.OpenWebLink -> {
                require(WebLinks.allowed(action.url)) { "Unsafe web link" }
                _events.send(TaskEditorEvent.OpenWebLink(action.url))
            }
        }
    }
    /** Explicit user action: drop stale edits and load current formal data, never silently overwrite them. */
    fun reloadLatest() {
        if (_state.value.busy || closed) return
        debounceJob?.cancel()
        _state.value = _state.value.copy(busy = true)
        operation {
            commits.withLock {
              try {
                drafts.clear(sessionId, Long.MAX_VALUE)
                sessionId = UUID.randomUUID().toString().also { handle["editor.sessionId"] = it; own(it) }
                handle["editor.creationId"] = UUID.randomUUID().toString()
                handle["editor.revision"] = 0L
                val snapshot = repository.snapshot()
                _state.value.session?.let { handle["taskId"] = it.taskId ?: it.creationId.takeIf { id -> snapshot.tasks[id]?.deletedAtUtcMillis == null && id in snapshot.tasks } }
                _state.value = TaskEditorUiState()
                load(recover = false)
              } finally { _state.value = _state.value.copy(busy = false) }
            }
        }
    }
}
