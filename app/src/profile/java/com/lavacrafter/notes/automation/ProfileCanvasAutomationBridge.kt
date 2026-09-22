package com.lavacrafter.notes.automation

import java.util.concurrent.ConcurrentHashMap

/** In-process profile driver registry. No debug diagnostics or instrumentation are involved. */
internal object ProfileCanvasAutomationBridge {
    const val enabled = true
    private val sessions = ConcurrentHashMap<String, ProfileCanvasAutomationSession>()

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
    }
}
