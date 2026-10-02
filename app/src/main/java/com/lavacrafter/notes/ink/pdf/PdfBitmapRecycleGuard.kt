package com.lavacrafter.notes.ink.pdf

import android.graphics.Bitmap
import com.lavacrafter.notes.performance.RenderAllocationProbe
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Prevents cache eviction from recycling a bitmap while a canvas draw pass may
 * still hold a snapshot returned by the coordinator.
 */
internal class PdfBitmapRecycleGuard {
    private val lock = Any()
    private val retiredBitmaps = Collections.newSetFromMap(IdentityHashMap<Bitmap, Boolean>())
    private val retirementInProgress = Collections.newSetFromMap(IdentityHashMap<Bitmap, Boolean>())
    private var activeDrawPasses: Int = 0

    fun acquireDrawPass(): PdfBitmapDrawPass {
        synchronized(lock) {
            activeDrawPasses += 1
        }
        return PdfBitmapDrawPass(::releaseDrawPass)
    }

    fun retire(bitmap: Bitmap) {
        val retirement = synchronized(lock) {
            if (bitmap.isRecycled || !retirementInProgress.add(bitmap)) {
                0
            } else if (activeDrawPasses > 0) {
                retiredBitmaps += bitmap
                1
            } else {
                2
            }
        }
        if (retirement != 0) RenderAllocationProbe.retired(bitmap)
        if (retirement == 2) {
            try {
                bitmap.recycleIfNeeded()
            } finally {
                synchronized(lock) { retirementInProgress.remove(bitmap) }
            }
        }
    }

    fun retiredByteCount(): Long = synchronized(lock) {
        retiredBitmaps.sumOf { bitmap -> bitmap.allocationByteCount.toLong() }
    }

    private fun releaseDrawPass() {
        val bitmapsToRecycle = synchronized(lock) {
            check(activeDrawPasses > 0) { "PDF bitmap draw pass released more than once" }
            activeDrawPasses -= 1
            if (activeDrawPasses == 0 && retiredBitmaps.isNotEmpty()) {
                retiredBitmaps.toList().also { retiredBitmaps.clear() }
            } else {
                emptyList()
            }
        }
        bitmapsToRecycle.forEach { bitmap ->
            try {
                bitmap.recycleIfNeeded()
            } finally {
                synchronized(lock) { retirementInProgress.remove(bitmap) }
            }
        }
    }

    private fun Bitmap.recycleIfNeeded() {
        try {
            if (!isRecycled) recycle()
        } finally {
            if (isRecycled) RenderAllocationProbe.released(this)
        }
    }
}

internal class PdfBitmapDrawPass(
    private var release: (() -> Unit)?,
) : AutoCloseable {
    override fun close() {
        release?.invoke()
        release = null
    }
}
