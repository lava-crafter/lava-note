package com.lavacrafter.notes.canvas.clipboard

import java.util.concurrent.CancellationException

internal class CanvasClipboardCopyRequest {
    private val version = synchronized(lock) { ++latest }

    fun isCurrent(): Boolean = synchronized(lock) { version == latest }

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
        if (version != latest) throw CancellationException("Image copy was superseded")
        block()
    }

    private companion object {
        val lock = Any()
        var latest = 0L
    }
}
