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

class TaskEditorViewModel(
    private val repository: TaskRepository,
    private val drafts: TaskDraftStore,
    private val library: LibraryRepository,
    private val targets: TargetResolvers,
    private val handle: SavedStateHandle,
    choiceSources: List<TargetChoiceSource>,
    val presentations: TargetPresentations,
    recentOpenedNoteIds: Flow<List<Long>> = flowOf(emptyList()),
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
    val choices = targetChoices(choiceSources).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private var sessionId = handle.get<String>("editor.sessionId") ?: UUID.randomUUID().toString().also { handle["editor.sessionId"] = it }
    private val initialCreationId = handle.get<String>("editor.creationId") ?: UUID.randomUUID().toString().also { handle["editor.creationId"] = it }
    private var closed = false
    private var targetJob: Job? = null

    init { operation { load() } }
    private fun operation(block: suspend () -> Unit) = viewModelScope.launch {
        try { block() } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { _state.value = _state.value.copy(loading = false, error = failure.message ?: "Operation failed") }
    }
    private suspend fun load() {
        val loadingSessionId = sessionId
        val restored = drafts.load(loadingSessionId)
        val snapshot = repository.snapshot()
        val creationId = handle.get<String>("editor.creationId") ?: initialCreationId
        val taskId = handle.get<String>("taskId") ?: creationId.takeIf { it in snapshot.tasks }
        val session = restored ?: run {
            val base = taskId?.let { TaskEditValues.from(snapshot, it) }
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
                revision = handle.get<Long>("editor.revision") ?: 0)
        }
        if (closed || sessionId != loadingSessionId) return
        handle["editor.creationId"] = session.creationId
        handle["editor.revision"] = session.revision
        // Persist a new creation identity before edits, making commit/cleanup recovery idempotent.
        drafts.save(session)
        if (closed || sessionId != loadingSessionId) return
        _state.value = TaskEditorUiState(session = session, snapshot = snapshot, loading = false)
        refreshTargets()
    }
    fun edit(transform: (TaskEditValues) -> TaskEditValues) {
        val current = _state.value
        val session = current.session ?: return
        if (closed || current.busy) return
        val value = transform(session.value)
        if (value == session.value) return
        val edited = session.copy(value = value, revision = session.revision + 1)
        handle["editor.revision"] = edited.revision
        _state.value = current.copy(session = edited, error = null, conflicts = emptySet())
        operation { drafts.save(edited) }
        refreshTargets()
    }
    suspend fun flushDraft() {
        try { _state.value.session?.takeIf { !closed }?.let { drafts.save(it) } }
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
    fun createLinkedNote(title: String, folderId: Long?, role: String) {
        if (_state.value.busy || closed || _state.value.session == null) return
        _state.value = _state.value.copy(busy = true)
        operation {
            try {
                require(title.isNotBlank()) { "Note title is required" }
                // Once confirmed, a library note lives independently of task save/discard or scope cancellation.
                val id = withContext(NonCancellable) { library.createNote(title.trim(), folderId) }
                _state.value = _state.value.copy(busy = false)
                addTarget(ObjectIdentity(ObjectKinds.NOTE, id.toString()), role)
            } finally { _state.value = _state.value.copy(busy = false) }
        }
    }
    fun save() {
        if (_state.value.busy || closed) return
        operation { commit(null) }
    }
    private suspend fun commit(after: EditorAction?) {
        if (closed || _state.value.busy) return
        val session = _state.value.session ?: return
        _state.value = _state.value.copy(busy = true, error = null, pendingAction = null)
        try {
            when (val result = repository.saveEditor(session)) {
                is EditorCommit.Conflict -> _state.value = _state.value.copy(conflicts = result.fields)
                is EditorCommit.Saved -> {
                    handle["taskId"] = result.taskId
                    val saved = session.copy(taskId = result.taskId, baseline = result.value, value = result.value, revision = session.revision + 1)
                    handle["editor.revision"] = saved.revision
                    _state.value = _state.value.copy(session = saved, snapshot = repository.snapshot(), conflicts = emptySet())
                    // Accept commit before cleanup. If cleanup fails the saved session prevents duplicate creation.
                    drafts.clear(sessionId, saved.revision)
                    _events.send(TaskEditorEvent.Saved(result.taskId))
                    refreshTargets()
                    if (after != null) execute(after)
                }
            }
        } finally { _state.value = _state.value.copy(busy = false) }
    }
    fun requestLeave(action: EditorAction) {
        if (_state.value.busy || closed) return
        if (_state.value.dirty) _state.value = _state.value.copy(pendingAction = action)
        else operation { execute(action) }
    }
    fun resolveLeave(choice: LeaveChoice) {
        val action = _state.value.pendingAction ?: return
        if (_state.value.busy) return
        _state.value = _state.value.copy(pendingAction = null)
        when (choice) {
            LeaveChoice.STAY -> Unit
            LeaveChoice.SAVE -> operation { commit(action) }
            LeaveChoice.DISCARD -> operation {
                if (closed || _state.value.busy) return@operation
                _state.value = _state.value.copy(busy = true)
                try {
                    val session = _state.value.session
                    if (session != null) {
                        drafts.clear(sessionId, session.revision)
                        if (action != EditorAction.Close) {
                            val snapshot = repository.snapshot()
                            val base = session.taskId?.let { TaskEditValues.from(snapshot, it) }
                            val value = base ?: repository.editorSeed(session.boardId, session.columnKey)
                            handle["editor.revision"] = session.revision + 1
                            _state.value = _state.value.copy(session = session.copy(baseline = base, value = value, revision = session.revision + 1), snapshot = snapshot, conflicts = emptySet())
                        }
                    }
                    execute(action)
                } finally { _state.value = _state.value.copy(busy = false) }
            }
        }
    }
    private suspend fun execute(action: EditorAction) {
        when (action) {
            EditorAction.Close -> {
                closed = true
                try {
                    // A failed/unknown-version recovery has no loaded session. Closing must not erase
                    // its file; only the explicitly confirmed reload/discard path may remove it.
                    _state.value.session?.let { drafts.clear(sessionId, it.revision) }
                    _events.send(TaskEditorEvent.Closed)
                } catch (failure: Throwable) { closed = false; throw failure }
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
        operation {
            _state.value = _state.value.copy(busy = true)
            try {
                drafts.clear(sessionId, Long.MAX_VALUE)
                sessionId = UUID.randomUUID().toString().also { handle["editor.sessionId"] = it }
                handle["editor.creationId"] = UUID.randomUUID().toString()
                handle["editor.revision"] = 0L
                val snapshot = repository.snapshot()
                _state.value.session?.let { handle["taskId"] = it.taskId ?: it.creationId.takeIf { id -> snapshot.tasks[id]?.deletedAtUtcMillis == null && id in snapshot.tasks } }
                _state.value = TaskEditorUiState()
                load()
            } finally { _state.value = _state.value.copy(busy = false) }
        }
    }
}
