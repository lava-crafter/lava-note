package com.lavacrafter.notes.workspace.ui

import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler as ComposeBackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.lavacrafter.notes.data.WorkspaceBackAction
import com.lavacrafter.notes.workspace.PaneDestination
import com.lavacrafter.notes.workspace.PaneId
import com.lavacrafter.notes.workspace.WorkspaceBackResult
import com.lavacrafter.notes.workspace.WorkspaceBackStateMachine
import com.lavacrafter.notes.workspace.WorkspaceTabRef
import com.lavacrafter.notes.workspace.WorkspaceViewModel

@Composable
internal fun WorkspaceBackHandler(
    focusedPaneId: PaneId,
    focusedNoteId: Long?,
    focusedDestination: PaneDestination?,
    rememberedAction: WorkspaceBackAction?,
    workspaceViewModel: WorkspaceViewModel,
    resetSignal: Int,
    onShowChoiceDialog: () -> Unit,
) {
    val context = LocalContext.current
    val stateMachine = remember { WorkspaceBackStateMachine() }
    LaunchedEffect(resetSignal) { stateMachine.reset() }
    ComposeBackHandler(enabled = focusedNoteId != null) {
        if (focusedDestination is PaneDestination.MathPage) {
            stateMachine.reset()
            workspaceViewModel.showCanvas(focusedPaneId, requireNotNull(focusedNoteId))
        } else {
            when (val result = stateMachine.onBack(SystemClock.uptimeMillis(), rememberedAction)) {
                WorkspaceBackResult.FirstBackArmed -> Toast.makeText(context, "再次返回以继续", Toast.LENGTH_SHORT).show()
                WorkspaceBackResult.ShowChoiceDialog -> onShowChoiceDialog()
                is WorkspaceBackResult.Execute -> executeWorkspaceBackAction(
                    result.action, focusedPaneId, focusedNoteId, workspaceViewModel,
                )
            }
        }
    }
}

internal fun executeWorkspaceBackAction(
    action: WorkspaceBackAction,
    focusedPaneId: PaneId,
    focusedNoteId: Long?,
    workspaceViewModel: WorkspaceViewModel,
) {
    when (action) {
        WorkspaceBackAction.CloseFocusedTab -> focusedNoteId?.let {
            workspaceViewModel.close(WorkspaceTabRef(focusedPaneId, it))
        }
        WorkspaceBackAction.CloseWorkspace -> workspaceViewModel.closeWorkspace()
    }
}
