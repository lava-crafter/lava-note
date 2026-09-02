package com.lavacrafter.notes.workspace

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.NoteDao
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

sealed interface WorkspaceEvent {
    data object MaxDocuments : WorkspaceEvent
}

class WorkspaceViewModel(
    private val noteDao: NoteDao,
    private val appPreferences: AppPreferences,
    private val workspaceRepository: WorkspaceRepository,
) : ViewModel() {
    private data class RuntimeViewportCapture(
        val workspace: WorkspaceState,
        val noteSessions: List<Pair<Long, PaneDocumentViewState>>,
    )

    private var controller = WorkspaceController()
    internal val sessionRegistry = WorkspaceSessionRegistry()
    private val _state = MutableStateFlow(controller.state)
    val state = _state.asStateFlow()
    private val _managerState = MutableStateFlow(WorkspaceManagerState(null, emptyMap()))
    val managerState = _managerState.asStateFlow()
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
    private val noteViewportRestoreStarted = mutableSetOf<Pair<WorkspaceId, TabId>>()
    private val persistedNoteViewports = mutableMapOf<Long, CanvasViewportSnapshot>()

    init {
        viewModelScope.launch { appPreferences.workspaceBackAction.collect { _rememberedBackAction.value = it } }
        viewModelScope.launch {
            workspaceRepository.observeAll().collect { workspaces ->
                val reconciled = workspaces.map { reconcileNotes(it) }
                _catalogWorkspaces.value = reconciled
                workspacePersistenceMutex.withLock {
                    refreshPersistedWorkspaceIds()
                }
            }
        }
        viewModelScope.launch {
            val dirty = workspaceRepository.dirtyWorkspace()
            _recoveryWorkspace.value = dirty?.let { reconcileNotes(it) }
        }
    }

    fun openNote(noteId: Long): OpenNoteResult {
        val existingInPane = controller.state.panes[controller.state.focusedPaneId]
            ?.tabIds
            ?.any { controller.state.tabs[it]?.noteId == noteId } == true
        if (!existingInPane && _managerState.value.globalTabCount >= MAX_OPEN_TABS) {
            _events.tryEmit(WorkspaceEvent.MaxDocuments)
            return OpenNoteResult.MaxDocuments
        }
        val result = controller.openNoteInFocusedPane(noteId)
        publish()
        if (result == OpenNoteResult.MaxDocuments) _events.tryEmit(WorkspaceEvent.MaxDocuments)
        if (result == OpenNoteResult.Opened) {
            viewModelScope.launch {
                noteDao.getNoteById(noteId)?.title?.let {
                    controller.updateDocumentTitle(noteId, it)
                    publish()
                }
            }
        }
        return result
    }
    fun openStandaloneNote(noteId: Long): OpenNoteResult {
        if (_managerState.value.globalTabCount >= MAX_OPEN_TABS) {
            _events.tryEmit(WorkspaceEvent.MaxDocuments)
            return OpenNoteResult.MaxDocuments
        }
        if (_managerState.value.activeWorkspaceId != null) captureCurrentWorkspaceBeforeSwitch()
        val standalone = WorkspaceController(
            WorkspaceState(
                metadata = WorkspaceMetadata(name = java.text.DateFormat.getDateTimeInstance().format(java.util.Date())),
                workspaceOrderKey = (_managerState.value.workspaces.values.maxOfOrNull { it.workspaceOrderKey } ?: -1L) + 1L,
            )
        )
        val result = standalone.createNewTab(noteId)
        if (result != OpenNoteResult.Opened) return result
        controller = standalone
        val workspace = standalone.state
        _state.value = workspace
        _managerState.value = WorkspaceManagerState(
            workspace.workspaceId,
            _managerState.value.workspaces + (workspace.workspaceId to workspace),
        )
        sessionRegistry.workspaceRuntime(workspace.workspaceId)
        viewModelScope.launch {
            noteDao.getNoteById(noteId)?.title?.let { title ->
                controller.updateDocumentTitle(noteId, title)
                publish()
            }
        }
        return result
    }
    fun focusPane(paneId: PaneId) {
        if (controller.focusPane(paneId)) publish()
    }
    fun splitPaneWithNote(paneId: PaneId, direction: SplitDirection, noteId: Long): PaneId? {
        if (_managerState.value.globalTabCount >= MAX_OPEN_TABS) return null
        val newPaneId = controller.splitPaneWithNote(paneId, direction, noteId)
        publish()
        if (newPaneId != null) {
            viewModelScope.launch {
                noteDao.getNoteById(noteId)?.title?.let {
                    controller.updateDocumentTitle(noteId, it)
                    publish()
                }
            }
        }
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

    fun moveStandaloneTabIntoWorkspace(
        source: WorkspaceTabRef,
        targetWorkspaceId: WorkspaceId,
        targetPaneId: PaneId,
        direction: SplitDirection,
    ): PaneId? {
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
        _state.value = updatedTarget
        _managerState.value = WorkspaceManagerState(targetWorkspaceId, updatedWorkspaces)
        sessionRegistry.prune(_managerState.value)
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

    fun restoreNoteCanvasViewportIfNeeded(
        workspaceId: WorkspaceId,
        tabId: TabId,
        noteId: Long,
        retainedRuntimeHasViewport: () -> Boolean,
    ) {
        if (retainedRuntimeHasViewport()) return
        viewModelScope.launch {
            val restoreKey = workspaceId to tabId
            val shouldLoad = noteViewportRestoreMutex.withLock {
                noteViewportRestoreStarted.add(restoreKey)
            }
            if (!shouldLoad) return@launch
            val restoredViewport = persistedNoteViewports[noteId]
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
            val updatedWorkspace = updateRuntimeCanvasViewport(workspaceId, tabId, noteId, restoredViewport)
                ?: run {
                    clearNoteViewportRestoreStarted(restoreKey)
                    return@launch
                }
            persistedNoteViewports[noteId] = restoredViewport
            persistRuntimeWorkspaceIfEligible(updatedWorkspace, foregroundDirty)
        }
    }

    suspend fun persistCanvasViewport(
        workspaceId: WorkspaceId,
        tabId: TabId,
        noteId: Long,
        viewport: CanvasViewportSnapshot,
    ) {
        val updatedWorkspace = updateRuntimeCanvasViewport(workspaceId, tabId, noteId, viewport)
        val noteViewState = updatedWorkspace?.tabs?.get(tabId)?.persistedViewState
            ?: workspaceRepository.loadNoteLastSession(noteId)?.copy(canvasViewport = viewport)
            ?: PaneDocumentViewState(canvasViewport = viewport)
        if (persistedNoteViewports[noteId] != viewport) {
            workspaceRepository.saveNoteLastSession(noteId, noteViewState)
            persistedNoteViewports[noteId] = viewport
        }
        updatedWorkspace?.let { persistRuntimeWorkspaceIfEligible(it, foregroundDirty) }
    }

    private fun updateRuntimeCanvasViewport(
        workspaceId: WorkspaceId,
        tabId: TabId,
        noteId: Long,
        viewport: CanvasViewportSnapshot,
    ): WorkspaceState? {
        while (true) {
            val manager = _managerState.value
            val workspace = manager.workspaces[workspaceId] ?: return null
            val tab = workspace.tabs[tabId]?.takeIf { it.noteId == noteId } ?: return null
            if (tab.persistedViewState.canvasViewport == viewport) return workspace

            val targetController = WorkspaceController(workspace)
            targetController.updateViewState(tabId) { viewState ->
                viewState.copy(canvasViewport = viewport)
            }
            val updatedWorkspace = targetController.state
            val updatedManager = WorkspaceManagerState(
                manager.activeWorkspaceId,
                manager.workspaces + (workspaceId to updatedWorkspace),
            )
            if (!_managerState.compareAndSet(manager, updatedManager)) continue

            val currentManager = _managerState.value
            if (currentManager.activeWorkspaceId == workspaceId &&
                currentManager.workspaces[workspaceId] == updatedWorkspace &&
                controller.state.workspaceId == workspaceId
            ) {
                controller = targetController
                _state.value = updatedWorkspace
            }
            return updatedWorkspace
        }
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
        _state.value = workspace
        _managerState.value = WorkspaceManagerState(
            activeWorkspaceId = workspaceId,
            workspaces = _managerState.value.workspaces + (workspaceId to workspace),
        )
        sessionRegistry.workspaceRuntime(workspaceId)
        sessionRegistry.prune(_managerState.value)
        return true
    }
    fun resolveRecovery(restore: Boolean) {
        val pending = _recoveryWorkspace.value ?: return
        viewModelScope.launch {
            if (restore) {
                controller = WorkspaceController(pending)
                _state.value = pending
                _managerState.value = WorkspaceManagerState(pending.workspaceId, mapOf(pending.workspaceId to pending))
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
        viewModelScope.launch {
            flushTabViewport(tab)
            close(tab)
        }
    }
    fun closeWorkspaceAfterViewportFlush() {
        val workspaceId = controller.state.workspaceId
        viewModelScope.launch {
            finalizeWorkspaceClose(workspaceId)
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
                _state.value = updated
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
                _state.value = updated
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
    fun setTabBarCollapsed(collapsed: Boolean) { controller.setTabBarCollapsed(collapsed); publish() }
    fun close(tab: WorkspaceTabRef) {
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
            sessionRegistry.prune(_managerState.value)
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
    fun openMath(paneId: PaneId, noteId: Long, target: MathEmbedReturnTarget) {
        controller.updateViewState(paneId, noteId) {
            it.copy(destination = PaneDestination.MathPage(target.workspaceId, target.workspacePageId, target))
        }
        publish()
    }
    fun showCanvas(paneId: PaneId, noteId: Long) {
        controller.updateViewState(paneId, noteId) { it.copy(destination = PaneDestination.Canvas) }
        publish()
    }
    fun confirmMathEmbed(paneId: PaneId, noteId: Long, payload: MathEmbedInsertPayload) {
        controller.updateViewState(paneId, noteId) {
            it.copy(
                destination = PaneDestination.Canvas,
                pendingMathEmbedInsert = payload,
                mathRefreshToken = it.mathRefreshToken + 1,
            )
        }
        publish()
    }
    fun consumeMathEmbed(paneId: PaneId, noteId: Long) {
        controller.updateViewState(paneId, noteId) { it.copy(pendingMathEmbedInsert = null) }
        publish()
    }
    internal fun documentSession(noteId: Long): WorkspaceRetainedDocumentState =
        sessionRegistry.documentState(noteId)

    internal fun paneSession(key: PaneDocumentKey): WorkspaceRetainedPaneState =
        sessionRegistry.paneState(key)

    private fun publish(schedule: Boolean = true) {
        _state.value = controller.state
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
        sessionRegistry.prune(_managerState.value)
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
            ?: remaining.values.maxByOrNull { it.metadata.lastActivatedAtUtcMillis }?.workspaceId
        _managerState.value = WorkspaceManagerState(nextId, remaining)
        sessionRegistry.prune(_managerState.value)
        if (controller.state.workspaceId == workspaceId) {
            val replacement = nextId?.let(remaining::get) ?: WorkspaceState()
            controller = WorkspaceController(replacement)
            _state.value = replacement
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

    private suspend fun flushTabViewport(tab: WorkspaceTabRef) {
        val workspace = _managerState.value.workspaces[tab.workspaceId] ?: return
        val tabState = workspace.tabs[tab.tabId]?.takeIf { it.noteId == tab.noteId } ?: return
        val viewport = runtimeCanvasViewport(tab.tabId)
        val viewState = if (viewport != null) {
            tabState.persistedViewState.copy(canvasViewport = viewport)
        } else {
            tabState.persistedViewState
        }
        workspaceRepository.saveNoteLastSession(tab.noteId, viewState)
        viewport?.let { persistedNoteViewports[tab.noteId] = it }
        // Room may suspend above while the user changes this workspace. Rebase the one viewport
        // update onto the latest state instead of restoring the stale snapshot captured before
        // the write; otherwise opening or editing another tab can be lost before close(tab).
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

    private suspend fun flushRuntimeViewports(workspaceId: WorkspaceId = controller.state.workspaceId): WorkspaceState? {
        val workspace = _managerState.value.workspaces[workspaceId] ?: return null
        val capture = captureRuntimeViewports(workspace)
        persistCapturedNoteSessions(capture.noteSessions)
        val latestWorkspace = _managerState.value.workspaces[workspaceId] ?: return null
        val updatedWorkspace = rebaseCapturedViewports(latestWorkspace, capture.workspace)
        if (updatedWorkspace != latestWorkspace) {
            _managerState.value = WorkspaceManagerState(
                _managerState.value.activeWorkspaceId,
                _managerState.value.workspaces + (workspaceId to updatedWorkspace),
            )
            if (controller.state.workspaceId == workspaceId) {
                controller = WorkspaceController(updatedWorkspace)
                _state.value = updatedWorkspace
            }
        }
        return updatedWorkspace
    }

    private fun rebaseCapturedViewports(
        latestWorkspace: WorkspaceState,
        capturedWorkspace: WorkspaceState,
    ): WorkspaceState {
        var updated = latestWorkspace
        capturedWorkspace.tabs.forEach { (tabId, capturedTab) ->
            val viewport = capturedTab.persistedViewState.canvasViewport ?: return@forEach
            val latestTab = updated.tabs[tabId]?.takeIf { it.noteId == capturedTab.noteId } ?: return@forEach
            if (latestTab.persistedViewState.canvasViewport != viewport) {
                updated = updated.copy(
                    tabs = updated.tabs + (
                        tabId to latestTab.copy(
                            persistedViewState = latestTab.persistedViewState.copy(canvasViewport = viewport),
                        )
                    ),
                )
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
        val noteSessions = mutableListOf<Pair<Long, PaneDocumentViewState>>()
        workspace.tabs.values.forEach { tab ->
            val viewport = runtimeCanvasViewport(tab.tabId) ?: return@forEach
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
            noteSessions += tab.noteId to nextViewState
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
        val finalWorkspace = flushRuntimeViewports(workspaceId) ?: return
        if (isRetainableWorkspace(finalWorkspace)) {
            persistWorkspaceExplicitly(finalWorkspace, foregroundDirty = false)
        } else {
            deletePersistedWorkspaceIfPresent(workspaceId)
        }
        removeWorkspaceFromRuntime(workspaceId)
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
    ) = workspacePersistenceMutex.withLock {
        val currentRuntime = _managerState.value.workspaces[state.workspaceId] ?: return@withLock
        if (currentRuntime != state) return@withLock
        if (!isRetainableWorkspace(state) && state.workspaceId !in persistedWorkspaceIds) return@withLock
        workspaceRepository.save(state, foregroundDirty)
        refreshPersistedWorkspaceIds()
    }

    private suspend fun persistWorkspaceExplicitly(
        state: WorkspaceState,
        foregroundDirty: Boolean?,
    ) = workspacePersistenceMutex.withLock {
        workspaceRepository.save(state, foregroundDirty)
        refreshPersistedWorkspaceIds()
    }

    private suspend fun deletePersistedWorkspaceIfPresent(workspaceId: WorkspaceId) =
        workspacePersistenceMutex.withLock {
            if (workspaceRepository.load(workspaceId) == null) return@withLock
            workspaceRepository.delete(workspaceId)
            refreshPersistedWorkspaceIds()
        }

    private suspend fun deleteWorkspacePersistently(workspaceId: WorkspaceId) =
        workspacePersistenceMutex.withLock {
            workspaceRepository.delete(workspaceId)
            refreshPersistedWorkspaceIds()
        }

    private suspend fun refreshPersistedWorkspaceIds() {
        persistedWorkspaceIds.clear()
        persistedWorkspaceIds.addAll(workspaceRepository.loadAll().map { it.workspaceId })
    }

    private suspend fun persistCapturedNoteSessions(
        noteSessions: List<Pair<Long, PaneDocumentViewState>>,
    ) {
        noteSessions.forEach { (noteId, viewState) ->
            workspaceRepository.saveNoteLastSession(noteId, viewState)
        }
    }

    private suspend fun reconcileNotes(restored: WorkspaceState): WorkspaceState {
        val restoredController = WorkspaceController(restored)
        val notesById = mutableMapOf<Long, com.lavacrafter.notes.data.NoteEntity?>()
        restored.tabs.values.map { it.noteId }.distinct().forEach { noteId ->
            notesById[noteId] = noteDao.getNoteById(noteId)
        }
        restored.tabs.values.toList().forEach { tab ->
            val note = notesById[tab.noteId]
            val paneId = restoredController.state.panes.values
                .firstOrNull { tab.tabId in it.tabIds }
                ?.paneId
                ?: return@forEach
            when {
                note == null -> restoredController.closeTab(paneId, tab.tabId)
                note.deletedAt != null -> restoredController.updateTabAvailability(tab.tabId, WorkspaceTabAvailability.InTrash)
                else -> restoredController.updateTabAvailability(tab.tabId, WorkspaceTabAvailability.Available)
            }
        }
        return restoredController.state
    }
}
