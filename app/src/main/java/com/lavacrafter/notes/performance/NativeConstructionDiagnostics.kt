// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.performance

/** Observes native ink page builds. No model/View/native handles cross this API. */
internal interface NativeConstructionDiagnosticSink {
    fun pageStarted(noteId: Long, branchId: String, pageId: Long): Long
    fun pageFinished(ticket: Long, rebuiltStrokes: Int, failed: Boolean, cancelled: Boolean = false)
}

/**
 * Test seam: unit tests install an observer to count or hold page builds.
 * The app never sets it, so it is null outside tests.
 */
internal object NativeConstructionDiagnostics {
    @Volatile var observer: NativeConstructionDiagnosticSink? = null
}
