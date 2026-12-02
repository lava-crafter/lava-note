// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.clipboard

import java.util.concurrent.CancellationException
import kotlinx.coroutines.CompletableDeferred

internal class CanvasClipboardCopyRequest {
    private val version = synchronized(lock) { ++latest }
    private var cancelled = false

    fun isCurrent(): Boolean = synchronized(lock) { !cancelled && version == latest }

    /** Stops this copy from publishing and from being accepted: the note it started in is closing (#157). */
    fun cancel() = synchronized(lock) { cancelled = true }

    fun ensureCurrent() { publish { } }

    /**
     * Runs [accept] only while this is still the newest copy. A superseded copy that already
     * published keeps its original: its snapshot stays on the clipboard until a newer copy
     * publishes or the clipboard moves on, and the newer copy may still fail (#157).
     */
    fun complete(accept: () -> Unit) {
        if (isCurrent()) accept()
    }

    fun <T> publish(block: () -> T): T = synchronized(lock) {
        if (cancelled || version != latest) throw CancellationException("Image copy was superseded")
        block()
    }

    private companion object {
        val lock = Any()
        var latest = 0L
    }
}

/**
 * #157: an image copy still writing its snapshot. [accepted] completes with true once the copy is
 * on the clipboard and accepted by its pane, and with false when it failed, was superseded or was
 * cancelled; a paste waiting for it pastes only after true.
 */
internal class PendingImageCopy(val request: CanvasClipboardCopyRequest) {
    val accepted = CompletableDeferred<Boolean>()
}
