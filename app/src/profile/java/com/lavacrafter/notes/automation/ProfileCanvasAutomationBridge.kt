// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import java.util.concurrent.ConcurrentHashMap

/** In-process profile driver registry. No debug diagnostics or instrumentation are involved. */
internal object ProfileCanvasAutomationBridge {
    const val enabled = true
    private val sessions = ConcurrentHashMap<String, ProfileCanvasAutomationSession>()
    private val branchLoads = ProfileBranchLoadProbe(android.os.SystemClock::elapsedRealtimeNanos)

    fun beginBranchLoad(noteId: Long) = branchLoads.begin(noteId)
    fun branchLoadStage(id: Long, stage: String) = branchLoads.stage(id, stage)
    fun finishBranchLoad(id: Long, failed: Boolean) = branchLoads.finish(id, failed)
    fun branchLoadSnapshot(noteId: Long) = branchLoads.snapshot(noteId)

    fun attach(session: ProfileCanvasAutomationSession) {
        sessions[session.sessionId] = session
    }

    fun detach(sessionId: String, session: ProfileCanvasAutomationSession) {
        sessions.remove(sessionId, session)
    }

    fun sessionsForNote(noteId: Long): List<ProfileCanvasAutomationSession> =
        sessions.values.filter { it.noteId == noteId }.sortedBy(ProfileCanvasAutomationSession::sessionId)

    fun clear() {
        sessions.clear()
        branchLoads.clear()
    }
}
