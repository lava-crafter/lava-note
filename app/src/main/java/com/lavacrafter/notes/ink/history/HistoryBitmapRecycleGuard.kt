package com.lavacrafter.notes.ink.history

import android.graphics.Bitmap
import com.lavacrafter.notes.performance.RenderAllocationProbe
import java.util.Collections
import java.util.IdentityHashMap

/** Delays physical Bitmap recycling until every active history draw pass has ended. */
internal class HistoryBitmapRecycleGuard {
    private val lock = Any()
    private val retired = Collections.newSetFromMap(IdentityHashMap<Bitmap, Boolean>())
    private val retiring = Collections.newSetFromMap(IdentityHashMap<Bitmap, Boolean>())
    private var activeDrawPasses = 0

    fun acquireDrawPass(): HistoryBitmapDrawPass {
        synchronized(lock) { activeDrawPasses += 1 }
        return HistoryBitmapDrawPass(::releaseDrawPass)
    }

    fun retire(bitmap: Bitmap) {
        val retirement = synchronized(lock) {
            if (bitmap.isRecycled || !retiring.add(bitmap)) {
                0
            } else if (activeDrawPasses > 0) {
                retired += bitmap
                1
            } else {
                2
            }
        }
        if (retirement != 0) RenderAllocationProbe.retired(bitmap)
        if (retirement == 2) recycle(bitmap)
    }

    fun retiredByteCount(): Long = synchronized(lock) {
        retired.sumOf { it.allocationByteCount.toLong() }
    }

    private fun releaseDrawPass() {
        val toRecycle = synchronized(lock) {
            check(activeDrawPasses > 0) { "History bitmap draw pass released more than once" }
            activeDrawPasses -= 1
            if (activeDrawPasses == 0) {
                retired.toList().also { retired.clear() }
            } else {
                emptyList()
            }
        }
        toRecycle.forEach(::recycle)
    }

    private fun recycle(bitmap: Bitmap) {
        try {
            if (!bitmap.isRecycled) bitmap.recycle()
        } finally {
            if (bitmap.isRecycled) RenderAllocationProbe.released(bitmap)
            synchronized(lock) { retiring.remove(bitmap) }
        }
    }
}

internal class HistoryBitmapDrawPass(private var release: (() -> Unit)?) : AutoCloseable {
    override fun close() {
        release?.invoke()
        release = null
    }
}
