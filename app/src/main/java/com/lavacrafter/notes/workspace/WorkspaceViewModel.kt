// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.tasks.noteIdentity
import com.lavacrafter.notes.data.WorkspaceBackAction
import com.lavacrafter.notes.math.MathEmbedInsertPayload
import com.lavacrafter.notes.math.MathEmbedReturnTarget
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val NOTE_ID_QUERY_BATCH_SIZE = 900

sealed interface WorkspaceEvent {
    data object MaxDocuments : WorkspaceEvent
    data object NoteUnavailable : WorkspaceEvent
    data object RenameFailed : WorkspaceEvent
}

class WorkspaceViewModel(
    private val noteDao: NoteDao,
    private val appPreferences: AppPreferences,
    private val workspaceRepository: WorkspaceRepository,
    val mathPageStateStore: com.lavacrafter.notes.data.MathPageStateStore,
    onDocumentUnloaded: (noteId: Long, saved: suspend () -> Unit) -> Unit = { _, _ -> },
    private val renameNote: suspend (noteId: Long, title: String) -> Unit = { _, _ -> throw UnsupportedOperationException("No library") },
    /** Copies a note, files as they are, into its folder under a new title. */
    private val copyNote: suspend (noteId: Long, title: String) -> Unit = { _, _ -> throw UnsupportedOperationException("No library") },
) : ViewModel() {
    /** See [copyNote]. */
    suspend fun copyNoteAs(noteId: Long, title: String) = copyNote(noteId, title)

    /** In this view model's scope, so closing the note right after does not lose the new name. */
    fun rename(noteId: Long, title: String) {
        viewModelScope.launch {
            try {
                renameNote(noteId, title)
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                // Uncaught it would end the process, and with it any strokes not saved yet.
                android.util.Log.e("WorkspaceViewModel", "note not renamed noteId=$noteId", failure)
                _events.emit(WorkspaceEvent.RenameFailed)
            }
        }
    }

    private data class ViewportSessionOwner(
        val workspaceId: WorkspaceId?,
        val paneId: PaneId?,
        val noteId: Long,
        val generation: Long,
    )

    private data class CapturedNoteSession(
        val tabId: TabId,
        val noteId: Long,
        val generation: Long,
        val viewState: PaneDocumentViewState,
    )

    private data class RuntimeViewportCapture(
        val workspace: WorkspaceState,
        val noteSessions: List<CapturedNoteSession>,
    )

    private var controller = WorkspaceController()
    internal val sessionRegistry = WorkspaceSessionRegistry(onDocumentUnloaded = onDocumentUnloaded)
    private val _state = MutableStateFlow(controller.state)
    val state = _state.asStateFlow()
    private val _managerState = MutableStateFlow(WorkspaceManagerState(null, emptyMap()))
    val managerState = _managerState.asStateFlow()

    /** One for all workspaces: the bar has the tabs of all of them, and going to another tab must not open it. */
    private val _tabBarCollapsed = MutableStateFlow(false)
    val tabBarCollapsed = _tabBarCollapsed.asStateFlow()
    private val _catalogWorkspaces = MutableStateFlow<List<WorkspaceState>>(emptyList())
    val catalogWorkspaces = _catalogWorkspaces.asStateFlow()
    private val _events = MutableSharedFlow<WorkspaceEvent>(extraBufferCapacity = 4)
    val events = _events.asSharedFlow()
    private val _rememberedBackAction = MutableStateFlow<WorkspaceBackAction?>(null)
    val rememberedBackAction = _rememberedBackAction.asStateFlow()
    private val _recoveryWorkspace = MutableStateFlow<WorkspaceState?>(null)
    val recoveryWorkspace = _recoveryWorkspace.asStateFlow()
    private var saveJob: Job? = null
    private var saveJobWorkspaceId: WorkspaceId? = null
    private var foregroundDirty = false
    private val workspacePersistenceMutex = Mutex()
    private val persistedWorkspaceIds = mutableSetOf<WorkspaceId>()
    private val noteViewportRestoreMutex = Mutex()
    private val noteViewportRestoreStarted = mutableMapOf<Pair<WorkspaceId, TabId>, Long>()
    private val noteViewportPersistenceMutex = Mutex()
    private val viewportSessionLock = Any()
    private var nextViewportGeneration = 0L
    private val latestViewportGenerationByNote = mutableMapOf<Long, Long>()
    private val viewportSessionByTab = mutableMapOf<TabId, ViewportSessionOwner>()
    private val persistedNoteViewports = mutableMapOf<Long, CanvasViewportSnapshot>()
    private val workspacesBeingClosed = mutableSetOf<WorkspaceId>()
    private val memoryPressureOwner = Any()
    private fun setWorkspaceState(workspace: WorkspaceState) {
        _state.value = workspace
    }

    /**
     * Open history (home Recent, note browser) records only notes the user opened or switched to:
     * opening a note, splitting one into a pane, or picking a tab. Restoring or switching
     * workspaces, focusing a pane and closing a tab do not count.
     */
    private fun recordOpened(noteId: Long) {
        viewModelScope.launch { appPreferences.recordNoteOpened(noteId) }
    }

    init {
        WorkspaceSessionMemoryPressure.register(memoryPressureOwner) { level ->
            sessionRegistry.handleMemoryPressure(level, viewModelScope)
        }
        viewModelScope.launch { appPreferences.workspaceBackAction.collect { _rememberedBackAction.value = it } }
        viewModelScope.launch { appPreferences.tabBarCollapsed.collect { _tabBarCollapsed.value = it } }
        // A math page saved in one pane; canvases of that note in other panes redraw their embeds.
        viewModelScope.launch { mathPageStateStore.sourceChanges.collect(::refreshCanvasMath) }
        viewModelScope.launch {
            workspaceRepository.cleanupLegacySingleTabWorkspaces()
            launch {
                kotlinx.coroutines.flow.combine(workspaceRepository.observeAll(), noteDao.observeAllNoteMetadata()) { workspaces, notes ->
                    workspaces to notes.associateBy { it.id }
                }.collect { (workspaces, notesById) ->
                    val reconciled = workspaces.map { reconcileNotes(it, notesById) }
                    _catalogWorkspaces.value = reconciled
                    workspacePersistenceMutex.withLock {
                        persistedWorkspaceIds.clear()
                        persistedWorkspaceIds.addAll(workspaces.map { it.workspaceId })
                    }
                }
            }
            launch {
                val dirty = workspaceRepository.dirtyWorkspace()
                _recoveryWorkspace.value = dirty?.let { workspace ->
                    val noteIds = workspace.tabs.values.map { it.noteId }.distinct()
                    val notesById = if (noteIds.isEmpty()) emptyMap() else {
                        loadNotesByIds(noteIds)
                    }
                    reconcileNotes(workspace, notesById)
                }
            }
            launch {
                noteDao.observeAllNoteMetadata().collect {
                    // Reload referenced identities on a signal, and rebase onto current runtime state.
                    // A stale initial Flow snapshot must not close a note opened after it was queried.
                    val checkedIds = _managerState.value.workspaces.values.flatMap { workspace -> workspace.tabs.values.map { it.noteId } }.toSet()
                    if (checkedIds.isEmpty()) return@collect
                    val notes = loadNotesByIds(checkedIds.toList())
                    val manager = _managerState.value
                    val updated = manager.workspaces.mapValues { (_, workspace) -> reconcileNotes(workspace, notes, checkedIds) }
                    if (updated != manager.workspaces) {
                        _managerState.value = WorkspaceManagerState(manager.activeWorkspaceId, updated)
                        updated[controller.state.workspaceId]?.let {
                            controller = WorkspaceController(it)
                            setWorkspaceState(it)
                        }
                        reconcileSessionRegistry()
                    }
                }
            }
        }
    }

    override fun onCleared() {
        WorkspaceSessionMemoryPressure.unregister(memoryPressureOwner)
        super.onCleared()
    }

    private suspend fun loadNotesByIds(noteIds: List<Long>): Map<Long, NoteEntity> =
        noteIds.chunked(NOTE_ID_QUERY_BATCH_SIZE)
            .flatMap { batch -> noteDao.getNotesByIds(batch) }
            .associateBy(NoteEntity::id)

    private val noteTargets = com.lavacrafter.notes.data.tasks.libraryTargetResolvers(noteDao)

    private suspend fun availableNote(noteId: Long): com.lavacrafter.notes.references.ResolvedTarget? {
        val target = noteDao.noteIdentity(noteId)?.let { noteTargets.resolve(it) }
        if (target?.availability == com.lavacrafter.notes.references.TargetAvailability.ACTIVE) return target
        _events.tryEmit(WorkspaceEvent.NoteUnavailable)
        return null
    }

    suspend fun openNote(noteId: Long): OpenNoteResult {
        val workspaceId = controller.state.workspaceId
        val paneId = controller.state.focusedPaneId
        val note = availableNote(noteId) ?: return OpenNoteResult.Unavailable
        // Resolution suspends. Do not redirect an old sidebar click into a newly focused workspace/pane.
        if (controller.state.workspaceId != workspaceId || controller.state.focusedPaneId != paneId) return OpenNoteResult.Unavailable
        val existingInPane = controller.state.panes[controller.state.focusedPaneId]
            ?.tabIds
            ?.any { controller.state.tabs[it]?.noteId == noteId } == true
        if (!existingInPane && _managerState.value.globalTabCount >= MAX_OPEN_TABS) {
            _events.tryEmit(WorkspaceEvent.MaxDocuments)
            return OpenNoteResult.MaxDocuments
        }
        val result = controller.openNoteInFocusedPane(noteId)
        note.title?.let { controller.updateDocumentTitle(noteId, it) }
        publish()
        if (result == OpenNoteResult.Opened || result == OpenNoteResult.Activated) recordOpened(noteId)
        if (result == OpenNoteResult.MaxDocuments) _events.tryEmit(WorkspaceEvent.MaxDocuments)
        return result
    }
    suspend fun openStandaloneNote(
        noteId: Long,
        notifyOnMaxDocuments: Boolean = true,
    ): OpenNoteResult {
        val note = availableNote(noteId) ?: return OpenNoteResult.Unavailable
        if (_managerState.value.globalTabCount >= MAX_OPEN_TABS) {
            if (notifyOnMaxDocuments) _events.tryEmit(WorkspaceEvent.MaxDocuments)
            return OpenNoteResult.MaxDocuments
        }
        if (_managerState.value.activeWorkspaceId != null) captureCurrentWorkspaceBeforeSwitch()
        val standalone = WorkspaceController(
            WorkspaceState(
                workspaceOrderKey = (_managerState.value.workspaces.values.maxOfOrNull { it.workspaceOrderKey } ?: -1L) + 1L,
            )
        )
        val result = standalone.createNewTab(noteId)
        if (result != OpenNoteResult.Opened) return result
        note.title?.let { standalone.updateDocumentTitle(noteId, it) }
        controller = standalone
        val workspace = standalone.state
        setWorkspaceState(workspace)
        recordOpened(noteId)
        _managerState.value = WorkspaceManagerState(
            workspace.workspaceId,
            _managerState.value.workspaces + (workspace.workspaceId to workspace),
        )
        sessionRegistry.workspaceRuntime(workspace.workspaceId)
        return result
    }
    fun focusPane(paneId: PaneId) {
        if (controller.focusPane(paneId)) publish()
    }
    suspend fun splitPaneWithNote(paneId: PaneId, direction: SplitDirection, noteId: Long): PaneId? {
        val workspaceId = controller.state.workspaceId
        val note = availableNote(noteId) ?: return null
        if (controller.state.workspaceId != workspaceId) return null
        if (_managerState.value.globalTabCount >= MAX_OPEN_TABS) return null
        val newPaneId = controller.splitPaneWithNote(paneId, direction, noteId)
        note.title?.let { controller.updateDocumentTitle(noteId, it) }
        publish()
        if (newPaneId != null) recordOpened(noteId)
        return newPaneId
    }
    fun allowedDropTargets(paneId: PaneId, noteId: Long): Set<SplitDirection> =
        controller.allowedDropTargets(paneId, noteId)
    fun allowedTabMoveTargets(targetWorkspaceId: WorkspaceId, paneId: PaneId, source: WorkspaceTabRef): Set<SplitDirection> {
        val sourceWorkspace = _managerState.value.workspaces[source.workspaceId] ?: return emptySet()
        val targetWorkspace = _managerState.value.workspaces[targetWorkspaceId] ?: return emptySet()
        val standalone = sourceWorkspace.tabs.size == 1 && sourceWorkspace.panes.size == 1 &&
            sourceWorkspace.tabs[source.tabId]?.noteId == source.noteId
        if (!standalone || source.workspaceId == targetWorkspaceId || targetWorkspace.panes.size >= MAX_VISIBLE_PANES) return emptySet()
        return targetWorkspace.layout.allowedSplitDirections(paneId)
    }

    suspend fun moveStandaloneTabIntoWorkspace(
        source: WorkspaceTabRef,
        targetWorkspaceId: WorkspaceId,
        targetPaneId: PaneId,
        direction: SplitDirection,
    ): PaneId? {
        availableNote(source.noteId) ?: return null
        val manager = _managerState.value
        val sourceWorkspace = manager.workspaces[source.workspaceId] ?: return null
        val targetWorkspace = manager.workspaces[targetWorkspaceId] ?: return null
        if (source.workspaceId == targetWorkspaceId || sourceWorkspace.tabs.size != 1 || sourceWorkspace.panes.size != 1) return null
        val tab = sourceWorkspace.tabs[source.tabId] ?: return null
        val targetController = WorkspaceController(targetWorkspace)
        val newPaneId = targetController.splitPaneWithExistingTab(targetPaneId, direction, tab) ?: return null
        val sourceCapture = captureRuntimeViewports(sourceWorkspace)
        val updatedTarget = targetController.state
        val updatedWorkspaces = (manager.workspaces - source.workspaceId) + (targetWorkspaceId to updatedTarget)
        controller = WorkspaceController(updatedTarget)
        setWorkspaceState(updatedTarget)
        _managerState.value = WorkspaceManagerState(targetWorkspaceId, updatedWorkspaces)
        reconcileSessionRegistry()
        viewModelScope.launch {
            persistCapturedNoteSessions(sourceCapture.noteSessions)
            persistRuntimeWorkspaceIfEligible(updatedTarget, foregroundDirty)
            deletePersistedWorkspaceIfPresent(source.workspaceId)
        }
        return newPaneId
    }
    fun updateSplitRatio(path: WorkspaceLayoutPath, ratio: Float) {
        controller.updateSplitRatio(path, ratio)
        publish()
    }
    fun switchPaneBranch(paneId: PaneId, noteId: Long, branchId: String) {
        controller.switchPaneBranch(paneId, noteId, branchId)
        publish()
    }
    fun updateReadingViewport(tabId: TabId, viewport: ReadingPageViewportState) {
        controller.updateViewState(tabId) { viewState ->
            viewState.copy(readingViewports = viewState.readingViewports + (viewport.pageId to viewport))
        }
        publish()
    }
    fun updateCanvasViewport(tabId: TabId, viewport: CanvasViewportSnapshot) {
        controller.updateViewState(tabId) { viewState ->
            viewState.copy(canvasViewport = viewport)
        }
        publish()
    }

    internal fun acquireCanvasViewportSession(
        workspaceId: WorkspaceId,
        paneId: PaneId,
        tabId: TabId,
        noteId: Long,
    ): Long = synchronized(viewportSessionLock) {
        val generation = ++nextViewportGeneration
        viewportSessionByTab[tabId] = ViewportSessionOwner(
            workspaceId = workspaceId,
            paneId = paneId,
            noteId = noteId,
            generation = generation,
        )
        latestViewportGenerationByNote[noteId] = generation
        generation
    }

    fun restoreNoteCanvasViewportIfNeeded(
        workspaceId: WorkspaceId,
        tabId: TabId,
        noteId: Long,
        retainedRuntimeHasViewport: () -> Boolean,
        generation: Long? = null,
    ) {
        if (retainedRuntimeHasViewport()) return
        val viewportGeneration = resolveViewportGeneration(workspaceId, tabId, noteId, generation)
        viewModelScope.launch {
            val restoreKey = workspaceId to tabId
            val shouldLoad = noteViewportRestoreMutex.withLock {
                if (noteViewportRestoreStarted[restoreKey] == viewportGeneration) {
                    false
                } else {
                    noteViewportRestoreStarted[restoreKey] = viewportGeneration
                    true
                }
            }
            if (!shouldLoad) return@launch
            val restoredViewport = cachedNoteViewport(noteId)
                ?: workspaceRepository.loadNoteLastSession(noteId)?.canvasViewport
                ?: run {
                    clearNoteViewportRestoreStarted(restoreKey)
                    return@launch
                }
            val tab = _managerState.value.workspaces[workspaceId]?.tabs?.get(tabId)
                ?: run {
                    clearNoteViewportRestoreStarted(restoreKey)
                    return@launch
                }
            if (retainedRuntimeHasViewport() || tab.persistedViewState.canvasViewport != null) return@launch
            if (tab.noteId != noteId) {
                clearNoteViewportRestoreStarted(restoreKey)
                return@launch
            }
            var updatedWorkspace: WorkspaceState? = null
            noteViewportPersistenceMutex.withLock {
                if (!isCurrentViewportGeneration(noteId, viewportGeneration)) return@withLock
                updatedWorkspace = updateRuntimeCanvasViewport(
                    workspaceId = workspaceId,
                    tabId = tabId,
                    noteId = noteId,
                    viewport = restoredViewport,
                    generation = viewportGeneration,
                ) ?: return@withLock
                if (!isCurrentViewportGeneration(noteId, viewportGeneration)) return@withLock
                cacheNoteViewportIfCurrent(noteId, viewportGeneration, restoredViewport)
            }
            val restoredWorkspace = updatedWorkspace ?: run {
                clearNoteViewportRestoreStarted(restoreKey)
                return@launch
            }
            if (!isCurrentViewportGeneration(noteId, viewportGeneration)) {
                clearNoteViewportRestoreStarted(restoreKey)
                return@launch
            }
            persistRuntimeWorkspaceIfEligible(
                state = restoredWorkspace,
                foregroundDirty = foregroundDirty,
                viewportOwnership = noteId to viewportGeneration,
            )
        }
    }

    suspend fun persistCanvasViewport(
        workspaceId: WorkspaceId,
        tabId: TabId,
        noteId: Long,
        viewport: CanvasViewportSnapshot,
        generation: Long? = null,
    ) {
        val viewportGeneration = resolveViewportGeneration(workspaceId, tabId, noteId, generation)
        var updatedWorkspace: WorkspaceState? = null
        noteViewportPersistenceMutex.withLock {
            if (!isCurrentViewportGeneration(noteId, viewportGeneration)) return@withLock
            updatedWorkspace = updateRuntimeCanvasViewport(
                workspaceId = workspaceId,
                tabId = tabId,
                noteId = noteId,
                viewport = viewport,
                generation = viewportGeneration,
            )
            if (!isCurrentViewportGeneration(noteId, viewportGeneration)) return@withLock
            val noteViewState = updatedWorkspace?.tabs?.get(tabId)?.persistedViewState
                ?: workspaceRepository.loadNoteLastSession(noteId)?.copy(canvasViewport = viewport)
                ?: PaneDocumentViewState(canvasViewport = viewport)
            if (!isCurrentViewportGeneration(noteId, viewportGeneration)) return@withLock
            workspaceRepository.saveNoteLastSession(noteId, noteViewState)
            if (!isCurrentViewportGeneration(noteId, viewportGeneration)) return@withLock
            cacheNoteViewportIfCurrent(noteId, viewportGeneration, viewport)
        }
        updatedWorkspace?.takeIf {
            isCurrentViewportGeneration(noteId, viewportGeneration)
        }?.let {
            persistRuntimeWorkspaceIfEligible(
                state = it,
                foregroundDirty = foregroundDirty,
                viewportOwnership = noteId to viewportGeneration,
            )
        }
    }

    private fun updateRuntimeCanvasViewport(
        workspaceId: WorkspaceId,
        tabId: TabId,
        noteId: Long,
        viewport: CanvasViewportSnapshot,
        generation: Long,
    ): WorkspaceState? {
        while (true) {
            var retry = false
            val updatedWorkspace = synchronized(viewportSessionLock) {
                if (!isCurrentViewportGenerationLocked(noteId, generation)) return null
                val manager = _managerState.value
                val workspace = manager.workspaces[workspaceId] ?: return null
                val tab = workspace.tabs[tabId]?.takeIf { it.noteId == noteId } ?: return null
                if (tab.persistedViewState.canvasViewport == viewport) return workspace

                val targetController = WorkspaceController(workspace)
                targetController.updateViewState(tabId) { viewState ->
                    viewState.copy(canvasViewport = viewport)
                }
                val nextWorkspace = targetController.state
                val updatedManager = WorkspaceManagerState(
                    manager.activeWorkspaceId,
                    manager.workspaces + (workspaceId to nextWorkspace),
                )
                if (!_managerState.compareAndSet(manager, updatedManager)) {
                    retry = true
                    null
                } else {
                    val currentManager = _managerState.value
                    if (currentManager.activeWorkspaceId == workspaceId &&
                        currentManager.workspaces[workspaceId] == nextWorkspace &&
                        controller.state.workspaceId == workspaceId
                    ) {
                        controller = targetController
                        setWorkspaceState(nextWorkspace)
                    }
                    nextWorkspace
                }
            }
            if (!retry) return updatedWorkspace
        }
    }

    private fun resolveViewportGeneration(
        workspaceId: WorkspaceId,
        tabId: TabId,
        noteId: Long,
        requestedGeneration: Long?,
    ): Long = synchronized(viewportSessionLock) {
        if (requestedGeneration != null) return@synchronized requestedGeneration
        val existing = viewportSessionByTab[tabId]
            ?.takeIf { it.noteId == noteId }
            ?.generation
        if (existing != null) return@synchronized existing

        val generation = ++nextViewportGeneration
        viewportSessionByTab[tabId] = ViewportSessionOwner(
            workspaceId = workspaceId,
            paneId = null,
            noteId = noteId,
            generation = generation,
        )
        latestViewportGenerationByNote[noteId] = generation
        generation
    }

    private fun viewportGenerationForCapture(
        workspaceId: WorkspaceId,
        tabId: TabId,
        noteId: Long,
    ): Long? = synchronized(viewportSessionLock) {
        val existing = viewportSessionByTab[tabId]
            ?.takeIf { it.noteId == noteId }
            ?.generation
        if (existing != null) return@synchronized existing
        if (noteId in latestViewportGenerationByNote) return@synchronized null

        val generation = ++nextViewportGeneration
        viewportSessionByTab[tabId] = ViewportSessionOwner(
            workspaceId = workspaceId,
            paneId = null,
            noteId = noteId,
            generation = generation,
        )
        latestViewportGenerationByNote[noteId] = generation
        generation
    }

    private fun isCurrentViewportGeneration(noteId: Long, generation: Long): Boolean =
        synchronized(viewportSessionLock) {
            isCurrentViewportGenerationLocked(noteId, generation)
        }

    private fun isCurrentViewportGenerationLocked(noteId: Long, generation: Long): Boolean =
        latestViewportGenerationByNote[noteId] == generation

    private fun cachedNoteViewport(noteId: Long): CanvasViewportSnapshot? =
        synchronized(viewportSessionLock) { persistedNoteViewports[noteId] }

    private fun cacheNoteViewportIfCurrent(
        noteId: Long,
        generation: Long,
        viewport: CanvasViewportSnapshot,
    ): Boolean = synchronized(viewportSessionLock) {
        if (!isCurrentViewportGenerationLocked(noteId, generation)) return@synchronized false
        persistedNoteViewports[noteId] = viewport
        true
    }

    private suspend fun clearNoteViewportRestoreStarted(key: Pair<WorkspaceId, TabId>) {
        noteViewportRestoreMutex.withLock {
            noteViewportRestoreStarted.remove(key)
        }
    }
    fun initializePaneBranch(paneId: PaneId, noteId: Long, branchId: String) {
        if (controller.initializePaneBranch(paneId, noteId, branchId)) publish()
    }
    fun handleBranchDeleted(noteId: Long, deletedBranchId: String, fallbackBranchId: String) {
        controller.replaceDeletedBranch(noteId, deletedBranchId, fallbackBranchId)
        sessionRegistry.removeBranch(noteId, deletedBranchId)
        publish()
    }
    fun closeWorkspace() {
        val workspaceId = controller.state.workspaceId
        viewModelScope.launch { finalizeWorkspaceClose(workspaceId) }
    }
    fun activateWorkspace(workspaceId: WorkspaceId): Boolean {
        val manager = _managerState.value
        if (workspaceId == manager.activeWorkspaceId) return false
        val workspace = manager.workspaces[workspaceId]
            ?: _catalogWorkspaces.value.firstOrNull { it.workspaceId == workspaceId }
            ?: return false
        if (manager.activeWorkspaceId != null) captureCurrentWorkspaceBeforeSwitch()
        controller = WorkspaceController(workspace)
        setWorkspaceState(workspace)
        _managerState.value = WorkspaceManagerState(
            activeWorkspaceId = workspaceId,
            workspaces = _managerState.value.workspaces + (workspaceId to workspace),
        )
        sessionRegistry.workspaceRuntime(workspaceId)
        reconcileSessionRegistry()
        return true
    }
    fun resolveRecovery(restore: Boolean) {
        val pending = _recoveryWorkspace.value ?: return
        viewModelScope.launch {
            if (restore) {
                val restored = reconcileNotes(pending, loadNotesByIds(pending.tabs.values.map { it.noteId }.distinct()))
                controller = WorkspaceController(restored)
                setWorkspaceState(restored)
                _managerState.value = WorkspaceManagerState(restored.workspaceId, mapOf(restored.workspaceId to restored))
            }
            workspaceRepository.markForegroundDirty(pending.workspaceId, false)
            _recoveryWorkspace.value = null
        }
    }
    fun onForeground() {
        foregroundDirty = true
        val snapshot = controller.state
        viewModelScope.launch { persistRuntimeWorkspaceIfEligible(snapshot, foregroundDirty = true) }
    }
    fun flushForBackground() {
        viewModelScope.launch { flushNow(clearDirty = true) }
    }
    fun closeAfterViewportFlush(tab: WorkspaceTabRef) {
        val generation = resolveViewportGeneration(tab.workspaceId, tab.tabId, tab.noteId, null)
        closeAfterViewportFlush(tab, generation)
    }
    fun closeAfterViewportFlush(tab: WorkspaceTabRef, generation: Long) {
        viewModelScope.launch {
            flushTabViewport(tab, generation)
            close(tab)
        }
    }
    fun closeWorkspaceAfterViewportFlush() {
        val workspaceId = controller.state.workspaceId
        viewModelScope.launch {
            finalizeWorkspaceClose(workspaceId)
        }
    }
    /** Closes every open workspace as [closeWorkspaceAfterViewportFlush] does; one opened after this call stays. */
    fun closeAllWorkspacesAfterViewportFlush() {
        val workspaceIds = _managerState.value.workspaces.keys.toList()
        viewModelScope.launch {
            workspaceIds.forEach { finalizeWorkspaceClose(it) }
        }
    }
    fun pinCurrent(pinned: Boolean = true) {
        setWorkspacePinned(controller.state.workspaceId, pinned)
    }
    fun setWorkspacePinned(workspaceId: WorkspaceId, pinned: Boolean) {
        val manager = _managerState.value
        val workspace = manager.workspaces[workspaceId]
            ?: _catalogWorkspaces.value.firstOrNull { it.workspaceId == workspaceId }
            ?: return
        val updated = workspace.copy(
            metadata = workspace.metadata.copy(
                isPinned = pinned,
                updatedAtUtcMillis = System.currentTimeMillis(),
            ),
        )
        cancelScheduledSave(workspaceId)
        if (workspaceId in manager.workspaces) {
            _managerState.value = WorkspaceManagerState(
                manager.activeWorkspaceId,
                manager.workspaces + (workspaceId to updated),
            )
            if (controller.state.workspaceId == workspaceId) {
                controller = WorkspaceController(updated)
                setWorkspaceState(updated)
            }
        }
        viewModelScope.launch {
            if (isRetainableWorkspace(updated)) {
                persistWorkspaceExplicitly(
                    updated,
                    foregroundDirty.takeIf { workspaceId in manager.workspaces },
                )
            } else {
                deletePersistedWorkspaceIfPresent(workspaceId)
            }
        }
    }
    fun renameWorkspace(workspaceId: WorkspaceId, name: String) {
        val trimmed = name.trim().take(60)
        if (trimmed.isBlank()) return
        val manager = _managerState.value
        val workspace = manager.workspaces[workspaceId]
            ?: _catalogWorkspaces.value.firstOrNull { it.workspaceId == workspaceId }
            ?: return
        val updated = workspace.copy(metadata = workspace.metadata.copy(name = trimmed, updatedAtUtcMillis = System.currentTimeMillis()))
        if (workspaceId in manager.workspaces) {
            _managerState.value = WorkspaceManagerState(
                manager.activeWorkspaceId,
                manager.workspaces + (workspaceId to updated),
            )
            if (controller.state.workspaceId == workspaceId) {
                controller = WorkspaceController(updated)
                setWorkspaceState(updated)
            }
        }
        cancelScheduledSave(workspaceId)
        viewModelScope.launch {
            if (workspaceId in manager.workspaces) {
                persistRuntimeWorkspaceIfEligible(updated, foregroundDirty)
            } else {
                persistWorkspaceExplicitly(updated, foregroundDirty = null)
            }
        }
    }
    fun deleteWorkspace(workspaceId: WorkspaceId) {
        removeWorkspaceFromRuntime(workspaceId)
        viewModelScope.launch { deleteWorkspacePersistently(workspaceId) }
    }
    fun rememberBackAction(action: WorkspaceBackAction) {
        _rememberedBackAction.value = action
        viewModelScope.launch { appPreferences.setWorkspaceBackAction(action) }
    }

    fun activate(tab: WorkspaceTabRef) {
        if (tab.workspaceId != controller.state.workspaceId) activateWorkspace(tab.workspaceId)
        controller.activateTab(tab)
        publish()
        val state = controller.state
        val activated = state.panes[tab.paneId]?.activeTabId == tab.tabId &&
            state.tabs[tab.tabId]?.availability == WorkspaceTabAvailability.Available
        if (activated) recordOpened(tab.noteId)
    }
    /**
     * What a tap in the tab bar does. While the page is split, the tab is shown in the focused pane, unless
     * another pane shows it. That also takes in a note that is open on its own; a workspace that is pinned
     * or named, or holds more, is an arrangement of the user's, and is gone to instead.
     */
    fun showTab(asked: WorkspaceTabRef) {
        // The second of two quick taps still names the place from before the first.
        val tab = currentRef(asked.tabId) ?: return
        // What is taken into a workspace that is being closed would be closed with it.
        if (controller.state.panes.size == 1 || controller.state.workspaceId in workspacesBeingClosed) return activate(tab)
        if (tab.workspaceId == controller.state.workspaceId) {
            if (!controller.showInFocusedPane(tab)) return
            publish()
        } else if (!takeInStandaloneTab(tab)) {
            return activate(tab)
        }
        if (controller.state.tabs[tab.tabId]?.availability == WorkspaceTabAvailability.Available) recordOpened(tab.noteId)
    }

    private fun takeInStandaloneTab(tab: WorkspaceTabRef): Boolean {
        val source = _managerState.value.workspaces[tab.workspaceId] ?: return false
        if (source.metadata.isPinned || source.metadata.name.isNotBlank() || source.tabs.size != 1 || tab.tabId !in source.tabs) return false
        val capture = captureRuntimeViewports(source)
        if (!controller.showExistingTabInFocusedPane(capture.workspace.tabs.getValue(tab.tabId))) return false
        cancelScheduledSave(source.workspaceId)
        _managerState.value = _managerState.value.let { WorkspaceManagerState(it.activeWorkspaceId, it.workspaces - source.workspaceId + (controller.state.workspaceId to controller.state)) }
        publish()
        val targetWorkspaceId = controller.state.workspaceId
        viewModelScope.launch {
            // Before the other is deleted: until then the tab is in neither, if the app ends.
            persistRuntimeWorkspaceAsItIs(targetWorkspaceId)
            persistCapturedNoteSessions(capture.noteSessions)
            deletePersistedWorkspaceIfPresent(source.workspaceId)
        }
        return true
    }
    fun duplicate(tab: WorkspaceTabRef): WorkspaceTabRef? {
        if (_managerState.value.globalTabCount >= MAX_OPEN_TABS) return null
        if (tab.workspaceId != controller.state.workspaceId) activateWorkspace(tab.workspaceId)
        return controller.duplicateTab(tab).also { publish() }
    }
    fun reorder(tab: WorkspaceTabRef, targetIndex: Int) {
        if (tab.workspaceId != controller.state.workspaceId) activateWorkspace(tab.workspaceId)
        if (controller.reorderTab(tab, targetIndex)) publish()
    }
    fun setTabBarCollapsed(collapsed: Boolean) {
        _tabBarCollapsed.value = collapsed
        viewModelScope.launch {
            try {
                appPreferences.setTabBarCollapsed(collapsed)
            } catch (failure: java.io.IOException) {
                // Uncaught it would end the process, and with it any strokes not saved yet.
                android.util.Log.e("WorkspaceViewModel", "collapsed tab bar not saved", failure)
            }
        }
    }
    fun close(asked: WorkspaceTabRef) {
        // The close waits for the position to be saved; a tap can have moved the tab by then.
        val tab = currentRef(asked.tabId) ?: return
        if (tab.workspaceId != controller.state.workspaceId) {
            val workspace = _managerState.value.workspaces[tab.workspaceId] ?: return
            val otherController = WorkspaceController(workspace)
            if (!otherController.closeTab(tab)) return
            if (otherController.state.tabs.isEmpty()) {
                removeWorkspaceFromRuntime(tab.workspaceId)
                viewModelScope.launch { deletePersistedWorkspaceIfPresent(tab.workspaceId) }
            } else {
                val workspaces = _managerState.value.workspaces + (tab.workspaceId to otherController.state)
                _managerState.value = WorkspaceManagerState(controller.state.workspaceId, workspaces)
                viewModelScope.launch {
                    persistRuntimeWorkspaceIfEligible(otherController.state, foregroundDirty)
                }
            }
            reconcileSessionRegistry()
            return
        }
        controller.closeTab(tab)
        if (controller.state.tabs.isEmpty()) {
            val workspaceId = controller.state.workspaceId
            removeWorkspaceFromRuntime(workspaceId)
            viewModelScope.launch { deletePersistedWorkspaceIfPresent(workspaceId) }
        } else {
            publish()
        }
    }
    private fun currentRef(tabId: TabId): WorkspaceTabRef? = _managerState.value.workspaces.values.firstNotNullOfOrNull { workspace ->
        val pane = workspace.panes.values.firstOrNull { tabId in it.tabIds } ?: return@firstNotNullOfOrNull null
        workspace.tabs[tabId]?.let { WorkspaceTabRef(workspace.workspaceId, pane.paneId, tabId, it.noteId) }
    }
    fun openMath(paneId: PaneId, noteId: Long, target: MathEmbedReturnTarget) {
        controller.updateViewState(paneId, noteId) {
            it.copy(destination = PaneDestination.MathPage(target.workspaceId, target.workspacePageId, target))
        }
        publish()
    }
    /**
     * For what a page reports after a load or a save. Another tab can be shown by then, also one of the same
     * note, or one of another workspace.
     */
    private fun updateViewStateWhereverItIs(tabId: TabId, transform: (PaneDocumentViewState) -> PaneDocumentViewState) {
        if (tabId in controller.state.tabs) {
            controller.updateViewState(tabId, transform)
            return publish()
        }
        val manager = _managerState.value
        val workspace = manager.workspaces.values.firstOrNull { tabId in it.tabs } ?: return
        val updated = WorkspaceController(workspace).apply { updateViewState(tabId, transform) }.state
        _managerState.value = WorkspaceManagerState(manager.activeWorkspaceId, manager.workspaces + (updated.workspaceId to updated))
        viewModelScope.launch { persistRuntimeWorkspaceIfEligible(updated, foregroundDirty) }
    }
    fun selectMathPage(tabId: TabId, workspaceId: Long, pageId: Long, target: MathEmbedReturnTarget?) {
        updateViewStateWhereverItIs(tabId) {
            // The Math screen reports its page only after an asynchronous load. By then the pane may have
            // already returned to the canvas; a late report must not pull it back.
            if (it.destination !is PaneDestination.MathPage) it
            else it.copy(destination = PaneDestination.MathPage(workspaceId, pageId, target))
        }
    }
    internal fun refreshCanvasMath(noteId: Long) {
        if (controller.refreshCanvasMath(noteId)) publish()
    }

    fun showCanvas(tabId: TabId) {
        updateViewStateWhereverItIs(tabId) {
            it.copy(destination = PaneDestination.Canvas, mathRefreshToken = it.mathRefreshToken + 1)
        }
    }
    fun confirmMathEmbed(tabId: TabId, payload: MathEmbedInsertPayload) {
        updateViewStateWhereverItIs(tabId) {
            it.copy(
                destination = PaneDestination.Canvas,
                pendingMathEmbedInsert = payload,
                mathRefreshToken = it.mathRefreshToken + 1,
            )
        }
    }
    /** Its canvas does this also on being left. */
    fun consumeMathEmbed(tabId: TabId) = updateViewStateWhereverItIs(tabId) { it.copy(pendingMathEmbedInsert = null) }
    internal fun documentSession(noteId: Long): WorkspaceRetainedDocumentState =
        sessionRegistry.documentState(noteId)

    internal fun paneSession(key: PaneDocumentKey): WorkspaceRetainedPaneState =
        sessionRegistry.paneState(key)

    private fun reconcileSessionRegistry() {
        sessionRegistry.prune(_managerState.value)
        sessionRegistry.reconcileActivity(_managerState.value, viewModelScope)
    }

    private fun publish(schedule: Boolean = true) {
        setWorkspaceState(controller.state)
        val manager = _managerState.value
        val isRuntimeWorkspace = controller.state.workspaceId in manager.workspaces || controller.state.tabs.isNotEmpty()
        val workspaces = if (isRuntimeWorkspace) {
            manager.workspaces + (controller.state.workspaceId to controller.state)
        } else {
            manager.workspaces
        }
        _managerState.value = WorkspaceManagerState(
            activeWorkspaceId = controller.state.workspaceId.takeIf { isRuntimeWorkspace },
            workspaces = workspaces,
        )
        reconcileSessionRegistry()
        if (schedule && isRuntimeWorkspace) scheduleSave(controller.state)
    }

    private fun scheduleSave(snapshot: WorkspaceState) {
        saveJob?.cancel()
        saveJobWorkspaceId = snapshot.workspaceId
        saveJob = viewModelScope.launch {
            delay(250L)
            persistRuntimeWorkspaceIfEligible(snapshot, foregroundDirty)
        }
    }

    private fun removeWorkspaceFromRuntime(workspaceId: WorkspaceId): WorkspaceState? {
        val manager = _managerState.value
        val removed = manager.workspaces[workspaceId] ?: return null
        cancelScheduledSave(workspaceId)
        val remaining = manager.workspaces - workspaceId
        val nextId = manager.activeWorkspaceId
            ?.takeIf { it != workspaceId && it in remaining }
            ?: remaining.values.maxByOrNull { it.metadata.updatedAtUtcMillis }?.workspaceId
        _managerState.value = WorkspaceManagerState(nextId, remaining)
        reconcileSessionRegistry()
        if (controller.state.workspaceId == workspaceId) {
            val replacement = nextId?.let(remaining::get) ?: WorkspaceState()
            controller = WorkspaceController(replacement)
            setWorkspaceState(replacement)
        }
        return removed
    }

    private suspend fun flushNow(clearDirty: Boolean) {
        saveJob?.cancelAndJoin()
        saveJob = null
        saveJobWorkspaceId = null
        flushRuntimeViewports()
        val snapshot = controller.state
        persistRuntimeWorkspaceIfEligible(snapshot, foregroundDirty = !clearDirty)
        if (clearDirty) {
            foregroundDirty = false
        }
    }

    private suspend fun flushTabViewport(tab: WorkspaceTabRef, generation: Long) {
        val workspace = _managerState.value.workspaces[tab.workspaceId] ?: return
        val tabState = workspace.tabs[tab.tabId]?.takeIf { it.noteId == tab.noteId } ?: return
        val viewport = runtimeCanvasViewport(tab.tabId)
        val viewState = if (viewport != null) {
            tabState.persistedViewState.copy(canvasViewport = viewport)
        } else {
            tabState.persistedViewState
        }
        var persisted = false
        noteViewportPersistenceMutex.withLock {
            if (!isCurrentViewportGeneration(tab.noteId, generation)) return@withLock
            workspaceRepository.saveNoteLastSession(tab.noteId, viewState)
            if (!isCurrentViewportGeneration(tab.noteId, generation)) return@withLock
            viewport?.let {
                if (!cacheNoteViewportIfCurrent(tab.noteId, generation, it)) return@withLock
            }
            persisted = true
        }
        if (!persisted) return
        // Room may suspend above while the user changes this workspace. Rebase the one viewport
        // update onto the latest state instead of restoring the stale snapshot captured before
        // the write; otherwise opening or editing another tab can be lost before close(tab).
        synchronized(viewportSessionLock) {
            if (!isCurrentViewportGenerationLocked(tab.noteId, generation)) return
            val latestWorkspace = _managerState.value.workspaces[tab.workspaceId] ?: return
            val latestTabState = latestWorkspace.tabs[tab.tabId]?.takeIf { it.noteId == tab.noteId } ?: return
            val latestViewState = if (viewport != null) {
                latestTabState.persistedViewState.copy(canvasViewport = viewport)
            } else {
                latestTabState.persistedViewState
            }
            val updatedWorkspace = latestWorkspace.copy(
                tabs = latestWorkspace.tabs + (tab.tabId to latestTabState.copy(persistedViewState = latestViewState)),
            )
            if (tab.workspaceId == controller.state.workspaceId) {
                controller = WorkspaceController(updatedWorkspace)
                publish(schedule = false)
            } else {
                _managerState.value = WorkspaceManagerState(
                    _managerState.value.activeWorkspaceId,
                    _managerState.value.workspaces + (tab.workspaceId to updatedWorkspace),
                )
            }
        }
    }

    private suspend fun flushRuntimeViewports(workspaceId: WorkspaceId = controller.state.workspaceId): WorkspaceState? {
        val workspace = _managerState.value.workspaces[workspaceId] ?: return null
        val capture = captureRuntimeViewports(workspace)
        persistCapturedNoteSessions(capture.noteSessions)
        val latestWorkspace = _managerState.value.workspaces[workspaceId] ?: return null
        val updatedWorkspace = rebaseCapturedViewports(latestWorkspace, capture)
        if (updatedWorkspace != latestWorkspace) {
            synchronized(viewportSessionLock) {
                val currentWorkspace = _managerState.value.workspaces[workspaceId] ?: return null
                if (currentWorkspace != latestWorkspace ||
                    capture.noteSessions.any {
                        !isCurrentViewportGenerationLocked(it.noteId, it.generation)
                    }
                ) {
                    return currentWorkspace
                }
                _managerState.value = WorkspaceManagerState(
                    _managerState.value.activeWorkspaceId,
                    _managerState.value.workspaces + (workspaceId to updatedWorkspace),
                )
                if (controller.state.workspaceId == workspaceId) {
                    controller = WorkspaceController(updatedWorkspace)
                    setWorkspaceState(updatedWorkspace)
                }
            }
        }
        return updatedWorkspace
    }

    private fun rebaseCapturedViewports(
        latestWorkspace: WorkspaceState,
        capture: RuntimeViewportCapture,
    ): WorkspaceState {
        var updated = latestWorkspace
        capture.noteSessions.forEach { session ->
            synchronized(viewportSessionLock) {
                if (isCurrentViewportGenerationLocked(session.noteId, session.generation)) {
                    val viewport = session.viewState.canvasViewport
                    val latestTab = updated.tabs[session.tabId]
                        ?.takeIf { it.noteId == session.noteId }
                    if (viewport != null && latestTab != null &&
                        latestTab.persistedViewState.canvasViewport != viewport
                    ) {
                        updated = updated.copy(
                            tabs = updated.tabs + (
                                session.tabId to latestTab.copy(
                                    persistedViewState = latestTab.persistedViewState.copy(canvasViewport = viewport),
                                )
                            ),
                        )
                    }
                }
            }
        }
        return updated
    }

    private fun runtimeCanvasViewport(tabId: TabId): CanvasViewportSnapshot? {
        val runtime = sessionRegistry.tabRuntime(tabId)
        if (!runtime.canvasUiState.initialViewportSet) return null
        val position = runtime.canvasViewportPositionForPersistence()
        if (!position.scale.isFinite() || position.scale <= 0f ||
            !position.screenOriginDocumentX.isFinite() || !position.screenOriginDocumentY.isFinite()
        ) return null
        return CanvasViewportSnapshot(position.scale, position.screenOriginDocumentX, position.screenOriginDocumentY)
    }

    private fun captureRuntimeViewports(workspace: WorkspaceState): RuntimeViewportCapture {
        var updated = workspace
        val noteSessions = mutableListOf<CapturedNoteSession>()
        workspace.tabs.values.forEach { tab ->
            val viewport = runtimeCanvasViewport(tab.tabId) ?: return@forEach
            val generation = viewportGenerationForCapture(workspace.workspaceId, tab.tabId, tab.noteId)
                ?: return@forEach
            synchronized(viewportSessionLock) {
                if (!isCurrentViewportGenerationLocked(tab.noteId, generation)) return@forEach
                val currentViewState = updated.tabs.getValue(tab.tabId).persistedViewState
                val nextViewState = currentViewState.copy(canvasViewport = viewport)
                if (nextViewState != currentViewState) {
                    updated = updated.copy(
                        tabs = updated.tabs + (
                            tab.tabId to updated.tabs.getValue(tab.tabId).copy(persistedViewState = nextViewState)
                        ),
                    )
                }
                persistedNoteViewports[tab.noteId] = viewport
                noteSessions += CapturedNoteSession(
                    tabId = tab.tabId,
                    noteId = tab.noteId,
                    generation = generation,
                    viewState = nextViewState,
                )
            }
        }
        return RuntimeViewportCapture(updated, noteSessions)
    }

    private fun captureCurrentWorkspaceBeforeSwitch() {
        val current = controller.state
        val capture = captureRuntimeViewports(current)
        cancelScheduledSave(current.workspaceId)
        val foregroundState = foregroundDirty
        _managerState.value = WorkspaceManagerState(
            _managerState.value.activeWorkspaceId,
            _managerState.value.workspaces + (current.workspaceId to capture.workspace),
        )
        viewModelScope.launch {
            persistCapturedNoteSessions(capture.noteSessions)
            persistRuntimeWorkspaceIfEligible(capture.workspace, foregroundState)
        }
    }

    private fun isRetainableWorkspace(state: WorkspaceState): Boolean =
        state.metadata.isPinned || state.tabs.size > 1

    private suspend fun finalizeWorkspaceClose(workspaceId: WorkspaceId) {
        cancelScheduledSave(workspaceId)
        workspacesBeingClosed += workspaceId
        try {
            val finalWorkspace = flushRuntimeViewports(workspaceId) ?: return
            if (isRetainableWorkspace(finalWorkspace)) {
                persistWorkspaceExplicitly(finalWorkspace, foregroundDirty = false)
            } else {
                deletePersistedWorkspaceIfPresent(workspaceId)
            }
            removeWorkspaceFromRuntime(workspaceId)
        } finally {
            workspacesBeingClosed -= workspaceId
        }
    }

    private fun cancelScheduledSave(workspaceId: WorkspaceId) {
        if (saveJobWorkspaceId != workspaceId) return
        saveJob?.cancel()
        saveJob = null
        saveJobWorkspaceId = null
    }

    private suspend fun persistRuntimeWorkspaceIfEligible(
        state: WorkspaceState,
        foregroundDirty: Boolean,
        viewportOwnership: Pair<Long, Long>? = null,
    ) = workspacePersistenceMutex.withLock {
        viewportOwnership?.let { (noteId, generation) ->
            if (!isCurrentViewportGeneration(noteId, generation)) return@withLock
        }
        val currentRuntime = _managerState.value.workspaces[state.workspaceId] ?: return@withLock
        if (currentRuntime != state) return@withLock
        if (!isRetainableWorkspace(state) && state.workspaceId !in persistedWorkspaceIds) return@withLock
        val persistedIds = workspaceRepository.save(state, foregroundDirty)
        persistedWorkspaceIds.clear()
        persistedWorkspaceIds.addAll(persistedIds)
    }

    /** The state when its turn comes: one captured before could undo a later save. */
    private suspend fun persistRuntimeWorkspaceAsItIs(workspaceId: WorkspaceId) = workspacePersistenceMutex.withLock {
        val state = _managerState.value.workspaces[workspaceId]?.takeIf(::isRetainableWorkspace) ?: return@withLock
        val persistedIds = workspaceRepository.save(state, foregroundDirty)
        persistedWorkspaceIds.clear()
        persistedWorkspaceIds.addAll(persistedIds)
    }

    private suspend fun persistWorkspaceExplicitly(
        state: WorkspaceState,
        foregroundDirty: Boolean?,
    ) = workspacePersistenceMutex.withLock {
        val persistedIds = workspaceRepository.save(state, foregroundDirty)
        persistedWorkspaceIds.clear()
        persistedWorkspaceIds.addAll(persistedIds)
    }

    private suspend fun deletePersistedWorkspaceIfPresent(workspaceId: WorkspaceId) =
        workspacePersistenceMutex.withLock {
            if (!workspaceRepository.workspaceExists(workspaceId)) return@withLock
            workspaceRepository.delete(workspaceId)
            persistedWorkspaceIds.remove(workspaceId)
        }

    private suspend fun deleteWorkspacePersistently(workspaceId: WorkspaceId) =
        workspacePersistenceMutex.withLock {
            workspaceRepository.delete(workspaceId)
            persistedWorkspaceIds.remove(workspaceId)
        }

    private suspend fun persistCapturedNoteSessions(
        noteSessions: List<CapturedNoteSession>,
    ) {
        noteSessions.forEach { session ->
            noteViewportPersistenceMutex.withLock {
                if (!isCurrentViewportGeneration(session.noteId, session.generation)) return@withLock
                workspaceRepository.saveNoteLastSession(session.noteId, session.viewState)
                if (!isCurrentViewportGeneration(session.noteId, session.generation)) return@withLock
                session.viewState.canvasViewport?.let {
                    cacheNoteViewportIfCurrent(session.noteId, session.generation, it)
                }
            }
        }
    }

    private fun reconcileNotes(
        restored: WorkspaceState,
        notesById: Map<Long, com.lavacrafter.notes.data.NoteEntity>,
        checkedIds: Set<Long> = restored.tabs.values.map { it.noteId }.toSet(),
    ): WorkspaceState {
        val restoredController = WorkspaceController(restored)
        restored.tabs.values.toList().forEach { tab ->
            if (tab.noteId !in checkedIds) return@forEach
            val note = notesById[tab.noteId]
            val paneId = restoredController.state.panes.values
                .firstOrNull { tab.tabId in it.tabIds }
                ?.paneId
                ?: return@forEach
            // Renamed here or in the library: the tab and the saved workspace follow.
            if (note != null && note.title != tab.title) restoredController.updateDocumentTitle(tab.noteId, note.title)
            when {
                note == null -> restoredController.closeTab(paneId, tab.tabId)
                note.deletedAt != null -> restoredController.updateTabAvailability(tab.tabId, WorkspaceTabAvailability.InTrash)
                else -> restoredController.updateTabAvailability(tab.tabId, WorkspaceTabAvailability.Available)
            }
        }
        return restoredController.state
    }
}
