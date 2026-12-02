// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceLayoutControlContractTest {
    @Test
    fun `unsupported layout options are not available by default`() {
        val state = WorkspaceLayoutControlState()

        assertFalse(state.isAvailable(WorkspaceLayoutOption.SplitLeftRight))
    }

    @Test
    fun `contract reports only explicitly available options`() {
        val state = WorkspaceLayoutControlState(
            availableOptions = setOf(WorkspaceLayoutOption.SinglePane),
            selectedOption = WorkspaceLayoutOption.SinglePane,
        )

        assertTrue(state.isAvailable(WorkspaceLayoutOption.SinglePane))
        assertFalse(state.isAvailable(WorkspaceLayoutOption.MultiPane))
    }

    @Test
    fun `contract keeps unavailable options out of the request surface`() {
        var requested: WorkspaceLayoutOption? = null
        val contract = WorkspaceLayoutControlContract(
            state = WorkspaceLayoutControlState(),
            onLayoutOptionRequested = { requested = it },
        )

        if (contract.state.isAvailable(WorkspaceLayoutOption.MultiPane)) {
            contract.onLayoutOptionRequested(WorkspaceLayoutOption.MultiPane)
        }

        assertFalse(contract.state.isAvailable(WorkspaceLayoutOption.MultiPane))
        assertFalse(requested != null)
    }
}
