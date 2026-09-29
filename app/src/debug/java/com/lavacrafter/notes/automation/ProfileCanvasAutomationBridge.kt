package com.lavacrafter.notes.automation

/** Debug uses instrumentation and richer diagnostics; profile automation is deliberately absent. */
internal object ProfileCanvasAutomationBridge {
    const val enabled = false
    fun attach(session: ProfileCanvasAutomationSession) = Unit
    fun detach(sessionId: String, session: ProfileCanvasAutomationSession) = Unit
}
