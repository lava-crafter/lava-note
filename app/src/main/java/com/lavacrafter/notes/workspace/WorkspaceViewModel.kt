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

sealed interface WorkspaceEvent {
    data object MaxDocuments : WorkspaceEvent
}

class WorkspaceViewModel(
    private val noteDao: NoteDao,
    private val appPreferences: AppPreferences,
    private val workspaceRepository: WorkspaceRepository,
) : ViewModel() {
    private var controller = WorkspaceController()
    internal val sessionRegistry = WorkspaceSessionRegistry()
    private val _state = MutableStateFlow(controller.state)
    val state = _state.asStateFlow()
    private val _managerState = MutableStateFlow(
        WorkspaceManagerState(controller.state.workspaceId, mapOf(controller.state.workspaceId to controller.state))
    )
    val managerState = _managerState.asStateFlow()
    private val _events = MutableSharedFlow<WorkspaceEvent>(extraBufferCapacity = 4)
    val events = _events.asSharedFlow()
    private val _rememberedBackAction = MutableStateFlow<WorkspaceBackAction?>(null)
    val rememberedBackAction = _rememberedBackAction.asStateFlow()
    private val _recoveryWorkspace = MutableStateFlow<WorkspaceState?>(null)
    val recoveryWorkspace = _recoveryWorkspace.asStateFlow()
    private var saveJob: Job? = null
    private var foregroundDirty = false

    init {
        viewModelScope.launch { appPreferences.workspaceBackAction.collect { _rememberedBackAction.value = it } }
        viewModelScope.launch {
            val dirty = workspaceRepository.dirtyWorkspace()
            _recoveryWorkspace.value = dirty?.let { reconcileNotes(it) }
            val restored = if (dirty == null) workspaceRepository.loadAll().map { reconcileNotes(it) } else emptyList()
            if (restored.isNotEmpty()) {
                val active = restored.maxBy { it.metadata.lastActivatedAtUtcMillis }
                controller = WorkspaceController(active)
                _state.value = active
                _managerState.value = WorkspaceManagerState(active.workspaceId, restored.associateBy { it.workspaceId })
            }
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
    fun focusPane(paneId: PaneId) {
        if (controller.focusPane(paneId)) publish()
    }
    fun splitPaneWithNote(paneId: PaneId, direction: SplitDirection, noteId: Long): PaneId? {
        if (_managerState.value.globalTabCount >= MAX_OPEN_TABS) return null
        val newPaneId = controller.splitPaneWithNote(paneId, direction, noteId)
        publish()
        if (newPaneId != null && state.value.documents[noteId]?.title == "笔记 $noteId") {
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
    fun updateSplitRatio(path: WorkspaceLayoutPath, ratio: Float) {
        controller.updateSplitRatio(path, ratio)
        publish()
    }
    fun switchPaneBranch(paneId: PaneId, noteId: Long, branchId: String) {
        controller.switchPaneBranch(paneId, noteId, branchId)
        publish()
    }
    fun initializePaneBranch(paneId: PaneId, noteId: Long, branchId: String) {
        if (controller.initializePaneBranch(paneId, noteId, branchId)) publish()
    }
    fun handleBranchDeleted(noteId: Long, deletedBranchId: String, fallbackBranchId: String) {
        controller.replaceDeletedBranch(noteId, deletedBranchId, fallbackBranchId)
        sessionRegistry.removeBranch(noteId, deletedBranchId)
        publish()
    }
    fun closeWorkspace() { controller.closeWorkspace(); publish() }
    fun activateWorkspace(workspaceId: WorkspaceId): Boolean {
        val workspace = _managerState.value.workspaces[workspaceId] ?: return false
        if (workspaceId == controller.state.workspaceId) return false
        viewModelScope.launch { workspaceRepository.save(controller.state, foregroundDirty) }
        controller = WorkspaceController(workspace)
        _state.value = workspace
        _managerState.value = _managerState.value.copy(activeWorkspaceId = workspaceId)
        sessionRegistry.workspaceRuntime(workspaceId)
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
        viewModelScope.launch { workspaceRepository.save(controller.state, foregroundDirty = true) }
    }
    fun flushForBackground() {
        viewModelScope.launch { flushNow(clearDirty = true) }
    }
    fun pinCurrent(pinned: Boolean = true) {
        viewModelScope.launch {
            val updated = workspaceRepository.setPinned(controller.state, pinned)
            controller = WorkspaceController(updated)
            _state.value = updated
        }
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
    fun setTabBarCollapsed(collapsed: Boolean) { controller.setTabBarCollapsed(collapsed); publish() }
    fun close(tab: WorkspaceTabRef) { controller.closeTab(tab); publish() }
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

    private fun publish() {
        _state.value = controller.state
        val workspaces = _managerState.value.workspaces + (controller.state.workspaceId to controller.state)
        _managerState.value = WorkspaceManagerState(controller.state.workspaceId, workspaces)
        sessionRegistry.prune(_managerState.value)
        scheduleSave()
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(250L)
            workspaceRepository.save(controller.state, foregroundDirty)
        }
    }

    private suspend fun flushNow(clearDirty: Boolean) {
        saveJob?.cancelAndJoin()
        saveJob = null
        workspaceRepository.save(controller.state, foregroundDirty = !clearDirty)
        if (clearDirty) {
            foregroundDirty = false
            workspaceRepository.markForegroundDirty(controller.state.workspaceId, false)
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
