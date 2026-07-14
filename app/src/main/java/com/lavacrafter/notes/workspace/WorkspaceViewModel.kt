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

sealed interface WorkspaceEvent {
    data object MaxDocuments : WorkspaceEvent
}

class WorkspaceViewModel(
    private val noteDao: NoteDao,
    private val appPreferences: AppPreferences,
) : ViewModel() {
    private val controller = WorkspaceController()
    internal val sessionRegistry = WorkspaceSessionRegistry()
    private val _state = MutableStateFlow(controller.state)
    val state = _state.asStateFlow()
    private val _events = MutableSharedFlow<WorkspaceEvent>(extraBufferCapacity = 4)
    val events = _events.asSharedFlow()
    private val _rememberedBackAction = MutableStateFlow<WorkspaceBackAction?>(null)
    val rememberedBackAction = _rememberedBackAction.asStateFlow()

    init {
        viewModelScope.launch { appPreferences.workspaceBackAction.collect { _rememberedBackAction.value = it } }
    }

    fun openNote(noteId: Long): OpenNoteResult {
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
    fun rememberBackAction(action: WorkspaceBackAction) {
        _rememberedBackAction.value = action
        viewModelScope.launch { appPreferences.setWorkspaceBackAction(action) }
    }

    fun activate(tab: WorkspaceTabRef) { controller.activateTab(tab); publish() }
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
        sessionRegistry.prune(controller.state)
        _state.value = controller.state
    }
}
