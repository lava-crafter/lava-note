// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.performance

/** Optional numeric startup observation. No observer is installed in Debug or Release. */
internal object StartupStateObservation {
    interface Observer {
        val observeLibraryFrames: Boolean get() = false
        /** Read inside the library draw, so bumping it makes Compose re-record that draw (Phase 6 §110). */
        val libraryRedrawTick: androidx.compose.runtime.State<Long>? get() = null
        fun event(name: String)
        fun ready(part: String)
        fun foldersLoaded(revision: String)
        fun notesLoaded(selection: String, revision: String)
        fun libraryState(selection: String, ready: Boolean, openTabs: Int, importing: Int,
                         notesRevision: String, foldersRevision: String)
        fun routeChanged(value: String)
        fun libraryDrawn()
    }

    @Volatile var observer: Observer? = null

    /** Metadata-only identity; called only when a Profile observer is installed. */
    fun revision(value: Any): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(value.toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
}
