package com.lavacrafter.notes.manager

import com.lavacrafter.notes.data.StrokeData
import org.junit.Assert.assertThrows
import org.junit.Test

class StrokeRebuildBatchTest {
    @Test fun activeBatchRejectsOtherThreadsBeforeNativeAccess() {
        val manager = StrokeManager()
        manager.rebuildStrokeBatch { rebuild ->
            var failure: Throwable? = null
            val thread = Thread {
                try { rebuild(emptyData()) } catch (t: Throwable) { failure = t }
            }
            thread.start()
            thread.join()
            org.junit.Assert.assertTrue(failure is IllegalStateException)
        }
    }

    @Test fun escapedRebuildCallbackCannotRetainOrReuseEndedScratch() {
        val manager = StrokeManager()
        val rebuild = manager.rebuildStrokeBatch { it }
        assertThrows(IllegalStateException::class.java) { rebuild(emptyData()) }
    }

    @Test fun exceptionalBatchStillInvalidatesTheCallback() {
        val manager = StrokeManager()
        lateinit var rebuild: (StrokeData) -> Stroke?
        assertThrows(IllegalArgumentException::class.java) {
            manager.rebuildStrokeBatch<Unit> { callback ->
                rebuild = callback
                throw IllegalArgumentException("load failed")
            }
        }
        assertThrows(IllegalStateException::class.java) { rebuild(emptyData()) }
    }

    private fun emptyData() = StrokeData(id = 1, points = emptyList(), color = 0xff000000.toInt(), width = 1f, toolType = 0, pageIndex = 0)
}
