// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace

import com.lavacrafter.notes.data.WorkspaceBackAction

sealed interface WorkspaceBackResult {
    data object FirstBackArmed : WorkspaceBackResult
    data object ShowChoiceDialog : WorkspaceBackResult
    data class Execute(val action: WorkspaceBackAction) : WorkspaceBackResult
}

class WorkspaceBackStateMachine(private val timeoutMillis: Long = 2_000L) {
    private var armedUntil: Long = Long.MIN_VALUE

    fun onBack(nowMillis: Long, rememberedAction: WorkspaceBackAction?): WorkspaceBackResult {
        if (nowMillis > armedUntil) {
            armedUntil = nowMillis + timeoutMillis
            return WorkspaceBackResult.FirstBackArmed
        }
        armedUntil = Long.MIN_VALUE
        return rememberedAction?.let(WorkspaceBackResult::Execute) ?: WorkspaceBackResult.ShowChoiceDialog
    }

    fun reset() {
        armedUntil = Long.MIN_VALUE
    }
}
