// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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

/** Profile-only view of preview generation, to prove a close raced one. Null in normal workloads. */
internal object PreviewGenerationDiagnostics {
    @Volatile var observer: ((noteId: Long, stage: String) -> Unit)? = null
}
