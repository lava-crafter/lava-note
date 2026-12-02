// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

/** Debug uses instrumentation and richer diagnostics; profile automation is deliberately absent. */
internal object ProfileCanvasAutomationBridge {
    const val enabled = false
    fun observeLifecycleReference(kind: String, value: Any) = Unit
    fun observeInkReference(value: Any) = Unit
    fun observePersistenceJob(job: kotlinx.coroutines.Job) = Unit
    fun persistenceWorkFailed() = Unit
    fun attach(session: ProfileCanvasAutomationSession) = Unit
    fun detach(sessionId: String, session: ProfileCanvasAutomationSession) = Unit
    fun beginBranchLoad(noteId: Long) = 0L
    fun branchLoadStage(id: Long, stage: String) = Unit
    fun finishBranchLoad(id: Long, failed: Boolean) = Unit
}
