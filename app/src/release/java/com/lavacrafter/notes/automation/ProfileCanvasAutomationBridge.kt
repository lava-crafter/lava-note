package com.lavacrafter.notes.automation

/** The shipping release has no benchmark control registry. */
internal object ProfileCanvasAutomationBridge {
    const val enabled = false
    fun attach(session: ProfileCanvasAutomationSession) = Unit
    fun detach(sessionId: String, session: ProfileCanvasAutomationSession) = Unit
}
