// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.clipboard

import com.lavacrafter.notes.data.ImageObjectData
import java.io.Closeable

/**
 * #157: the lease one canvas pane holds on the original behind its own app clipboard image. The
 * writer is shared by every pane, so a pane never releases the writer's original directly: it
 * drops its own lease, and only retires the writer's hold on the original it copied itself.
 * Main thread only.
 */
internal class AppClipboardOriginalHold(private val writer: CanvasClipboardWriter) : Closeable {
    private var lease: ClipboardOriginal.Lease? = null
    private var path: String? = null

    /**
     * Follows the pane's app clipboard image. Moving off an image (Delete clears it, a stroke copy
     * replaces it) drops this pane's lease and retires the writer's hold on it (`0ea117dc`).
     */
    fun follow(image: ImageObjectData?) {
        val next = image?.sourcePath
        if (next == path) return
        val previous = path
        lease?.close()
        lease = image?.let(writer::acquireOriginal)
        path = next
        if (previous != null) writer.retireOriginal(previous)
    }

    /** A lease for pasting [image]: from this pane's hold, or else from the writer. */
    fun acquire(image: ImageObjectData): Closeable? =
        lease?.takeIf { path == image.sourcePath }?.acquire() ?: writer.acquireOriginal(image)

    /** The pane is going away; the writer keeps its own hold, so another note can still paste it. */
    override fun close() {
        lease?.close()
        lease = null
        path = null
    }
}
