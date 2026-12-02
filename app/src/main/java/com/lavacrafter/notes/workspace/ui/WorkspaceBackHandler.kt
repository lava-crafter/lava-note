// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler as ComposeBackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.lavacrafter.notes.R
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
    focusedTab: WorkspaceTabRef?,
    focusedDestination: PaneDestination?,
    globalTabCount: Int,
    rememberedAction: WorkspaceBackAction?,
    workspaceViewModel: WorkspaceViewModel,
    resetSignal: Int,
    onShowChoiceDialog: () -> Unit,
    onCloseTab: (WorkspaceTabRef) -> Unit = workspaceViewModel::close,
    onCloseWorkspace: () -> Unit = workspaceViewModel::closeWorkspace,
) {
    val context = LocalContext.current
    val backAgainToClose = stringResource(R.string.workspace_back_again_to_close)
    val backAgainToContinue = stringResource(R.string.workspace_back_again_to_continue)
    val stateMachine = remember { WorkspaceBackStateMachine() }
    var singleTabFirstBackAt by remember { androidx.compose.runtime.mutableLongStateOf(Long.MIN_VALUE) }
    LaunchedEffect(resetSignal) {
        stateMachine.reset()
        singleTabFirstBackAt = Long.MIN_VALUE
    }
    LaunchedEffect(focusedPaneId, focusedTab?.tabId, focusedDestination) {
        stateMachine.reset()
        singleTabFirstBackAt = Long.MIN_VALUE
    }
    // MathPageScreen owns the higher-priority back action.  Keeping this handler
    // disabled on that destination prevents the workspace's single-tab exit path
    // from consuming the system back first.
    ComposeBackHandler(enabled = focusedTab != null && focusedDestination !is PaneDestination.MathPage) {
        if (globalTabCount == 1) {
            val now = SystemClock.uptimeMillis()
            if (now - singleTabFirstBackAt <= 2_000L) {
                onCloseTab(requireNotNull(focusedTab))
                singleTabFirstBackAt = Long.MIN_VALUE
            } else {
                singleTabFirstBackAt = now
                Toast.makeText(
                    context,
                    backAgainToClose,
                    Toast.LENGTH_SHORT,
                ).show()
            }
            return@ComposeBackHandler
        }
        when (val result = stateMachine.onBack(SystemClock.uptimeMillis(), rememberedAction)) {
            WorkspaceBackResult.FirstBackArmed -> Toast.makeText(
                context,
                backAgainToContinue,
                Toast.LENGTH_SHORT,
            ).show()
            WorkspaceBackResult.ShowChoiceDialog -> onShowChoiceDialog()
            is WorkspaceBackResult.Execute -> executeWorkspaceBackAction(
                result.action, focusedTab, workspaceViewModel,
                closeTab = onCloseTab,
                closeWorkspace = onCloseWorkspace,
            )
        }
    }
}

internal fun executeWorkspaceBackAction(
    action: WorkspaceBackAction,
    focusedTab: WorkspaceTabRef?,
    workspaceViewModel: WorkspaceViewModel,
    closeTab: (WorkspaceTabRef) -> Unit = workspaceViewModel::close,
    closeWorkspace: () -> Unit = workspaceViewModel::closeWorkspace,
) {
    when (action) {
        WorkspaceBackAction.CloseFocusedTab -> focusedTab?.let(closeTab)
        WorkspaceBackAction.CloseWorkspace -> closeWorkspace()
    }
}
