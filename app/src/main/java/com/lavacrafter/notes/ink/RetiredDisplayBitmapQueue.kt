package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import java.util.ArrayDeque

/** Frame-aged display bitmap retirement; ownership and logging remain in the renderer. */
internal class RetiredDisplayBitmapQueue {
    private data class Entry(val bitmap: Bitmap, val enqueuedRenderFrameId: Long)
    private val entries = ArrayDeque<Entry>()

    val size: Int @Synchronized get() = entries.size

    @Synchronized
    fun enqueue(bitmap: Bitmap, enqueuedRenderFrameId: Long) {
        entries.addLast(Entry(bitmap, enqueuedRenderFrameId))
    }

    @Synchronized
    fun drain(renderFrameId: Long, force: Boolean, minRenderFrameAge: Long): Int {
        var drainedCount = 0
        while (entries.isNotEmpty()) {
            val retiredBitmap = entries.first()
            if (!force && renderFrameId - retiredBitmap.enqueuedRenderFrameId < minRenderFrameAge) break
            entries.removeFirst()
            if (!retiredBitmap.bitmap.isRecycled) {
                retiredBitmap.bitmap.recycle()
                drainedCount += 1
            }
        }
        return drainedCount
    }

    @Synchronized
    fun residentBytes(): Long = entries.sumOf { entry ->
        if (entry.bitmap.isRecycled) 0L else entry.bitmap.allocationByteCount.toLong()
    }
}
