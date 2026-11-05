package com.lavacrafter.notes.canvas.clipboard

import java.util.concurrent.CancellationException
import com.lavacrafter.notes.data.ImageObjectData

internal class CanvasClipboardCopyRequest {
    private val version = synchronized(lock) { ++latest }

    fun isCurrent(): Boolean = synchronized(lock) { version == latest }

    fun ensureCurrent() { publish { } }

    fun complete(writer: CanvasClipboardWriter, image: ImageObjectData, accept: () -> Unit) {
        if (isCurrent()) accept() else writer.releaseOriginal(image)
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
