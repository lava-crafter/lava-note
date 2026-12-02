// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace

import com.lavacrafter.notes.data.WorkspaceBackAction
import org.junit.Assert.assertEquals
import org.junit.Test

class WorkspaceBackStateMachineTest {
    @Test fun `first back arms without closing and second shows choice`() {
        val machine = WorkspaceBackStateMachine()
        assertEquals(WorkspaceBackResult.FirstBackArmed, machine.onBack(1_000L, null))
        assertEquals(WorkspaceBackResult.ShowChoiceDialog, machine.onBack(2_500L, null))
    }

    @Test fun `timeout resets to first back`() {
        val machine = WorkspaceBackStateMachine()
        machine.onBack(1_000L, null)
        assertEquals(WorkspaceBackResult.FirstBackArmed, machine.onBack(3_001L, null))
    }

    @Test fun `remembered action still requires two backs`() {
        val machine = WorkspaceBackStateMachine()
        val action = WorkspaceBackAction.CloseWorkspace
        assertEquals(WorkspaceBackResult.FirstBackArmed, machine.onBack(1_000L, action))
        assertEquals(WorkspaceBackResult.Execute(action), machine.onBack(2_000L, action))
    }

    @Test fun `reset makes next back the first`() {
        val machine = WorkspaceBackStateMachine()
        machine.onBack(1_000L, null)
        machine.reset()
        assertEquals(WorkspaceBackResult.FirstBackArmed, machine.onBack(1_500L, null))
    }
}
