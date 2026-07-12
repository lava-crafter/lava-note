package com.lavacrafter.notes.workspace

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.math.MathEmbedInsertPayload
import com.lavacrafter.notes.math.MathEmbedReturnTarget
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface WorkspaceEvent {
    data object TabClosed : WorkspaceEvent
    data object MaxDocuments : WorkspaceEvent
}

class WorkspaceViewModel(application: Application) : AndroidViewModel(application) {
    private val controller = WorkspaceController()
    private val noteDao = AppDatabase.getDatabase(application).noteDao()
    private val _state = MutableStateFlow(controller.state)
    val state = _state.asStateFlow()
    private val _events = MutableSharedFlow<WorkspaceEvent>(extraBufferCapacity = 4)
    val events = _events.asSharedFlow()

    fun openNote(noteId: Long): OpenNoteResult {
        val result = controller.openNote(noteId)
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

    fun activate(noteId: Long) { controller.activate(ROOT_PANE_ID, noteId); publish() }
    fun setTabBarCollapsed(collapsed: Boolean) { controller.setTabBarCollapsed(ROOT_PANE_ID, collapsed); publish() }
    fun close(noteId: Long) {
        if (controller.closeTab(ROOT_PANE_ID, noteId)) {
            publish()
            _events.tryEmit(WorkspaceEvent.TabClosed)
        }
    }
    fun restore(): Boolean = controller.restoreRecentlyClosed().also { publish() }
    fun dismissRecentlyClosed() { controller.dismissRecentlyClosed(); publish() }
    fun openMath(noteId: Long, target: MathEmbedReturnTarget) {
        controller.updateViewState(ROOT_PANE_ID, noteId) {
            it.copy(destination = PaneDestination.MathPage(target.workspaceId, target.workspacePageId, target))
        }
        publish()
    }
    fun showCanvas(noteId: Long) {
        controller.updateViewState(ROOT_PANE_ID, noteId) { it.copy(destination = PaneDestination.Canvas) }
        publish()
    }
    fun confirmMathEmbed(noteId: Long, payload: MathEmbedInsertPayload) {
        controller.updateViewState(ROOT_PANE_ID, noteId) {
            it.copy(
                destination = PaneDestination.Canvas,
                pendingMathEmbedInsert = payload,
                mathRefreshToken = it.mathRefreshToken + 1,
            )
        }
        publish()
    }
    fun consumeMathEmbed(noteId: Long) {
        controller.updateViewState(ROOT_PANE_ID, noteId) { it.copy(pendingMathEmbedInsert = null) }
        publish()
    }
    private fun publish() { _state.value = controller.state }
}
