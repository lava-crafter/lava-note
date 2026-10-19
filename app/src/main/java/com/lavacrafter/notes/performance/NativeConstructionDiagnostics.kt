package com.lavacrafter.notes.performance

/** Optional low-frequency diagnostic boundary. No model/View/native handles cross this API. */
internal interface NativeConstructionDiagnosticSink {
    fun pageStarted(noteId: Long, branchId: String, pageId: Long): Long
    fun pageFinished(ticket: Long, rebuiltStrokes: Int, failed: Boolean, cancelled: Boolean = false)
    fun rendererCreated(kind: String): Long
    fun rendererClosed(ticket: Long)
}

/** Installed only by the explicit debuggable Profile diagnostic; null in normal workloads. */
internal object NativeConstructionDiagnostics {
    @Volatile var observer: NativeConstructionDiagnosticSink? = null
}
