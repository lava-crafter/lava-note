// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.manager

import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.PenMode
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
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

    @Test fun reusableStrokeMustMatchEveryRebuildInputAfterSanitizing() {
        val manager = StrokeManager()
        val data = storedData()
        val candidate = builtFrom(data)
        assertTrue(manager.rebuildsIdentically(data, candidate))
        // A repeated sample is dropped by the rebuild too, so it does not change the result.
        assertTrue(manager.rebuildsIdentically(data.copy(points = data.points + data.points.last()), candidate))

        val moved = data.points.mapIndexed { index, point -> if (index == 1) point.copy(x = 9f) else point }
        assertFalse(manager.rebuildsIdentically(data.copy(points = moved), candidate))
        assertFalse(manager.rebuildsIdentically(data.copy(color = 0xff00ff00.toInt()), candidate))
        assertFalse(manager.rebuildsIdentically(data.copy(penMode = PenMode.FIXED.storageValue), candidate))
        assertFalse(manager.rebuildsIdentically(data.copy(pageId = 8L), candidate))
        assertFalse(manager.rebuildsIdentically(data.copy(strokeUnitLengthCm = 0.5f), candidate))
        assertFalse(manager.rebuildsIdentically(data.copy(coordinateSpace = StrokeCoordinateSpace.DocumentGlobal), candidate))
        assertFalse(manager.rebuildsIdentically(data.copy(id = 4), candidate))
    }

    @Test fun batchReturnsMatchingReusableStrokeWithoutNativeConstruction() {
        val manager = StrokeManager()
        val data = storedData()
        val candidate = builtFrom(data)
        val rebuilt = manager.rebuildStrokeBatch(mapOf(data.id to candidate)) { rebuild -> rebuild(data) }
        assertSame(candidate, rebuilt)
    }

    private fun emptyData() = StrokeData(id = 1, points = emptyList(), color = 0xff000000.toInt(), width = 1f, toolType = 0, pageIndex = 0)

    private fun storedData() = StrokeData(
        id = 3,
        points = listOf(PointData(1f, 2f, 0.5f, 10L), PointData(3f, 4f, 0.6f, 5L), PointData(5f, 6f, 0.7f, 20L)),
        color = 0xff000000.toInt(), width = 4f, toolType = 0, pageIndex = 1, pageId = 7L,
        coordinateSpace = StrokeCoordinateSpace.PageLocal,
    )

    /** The fields buildStrokeFromData would set, with times made monotonic as the rebuild does. */
    private fun builtFrom(data: StrokeData) = Stroke(
        id = data.id,
        brush = Brush(
            type = ToolType.PEN, color = data.color, size = data.width,
            penMode = PenMode.fromStorageValue(data.penMode), epsilon = data.epsilon,
        ),
        inkStroke = allocateWithoutConstructor(InkStroke::class.java),
        points = listOf(
            StrokePoint(1f, 2f, 0.5f, 10L), StrokePoint(3f, 4f, 0.6f, 10L), StrokePoint(5f, 6f, 0.7f, 20L),
        ),
        pageIndex = data.pageIndex,
        strokeUnitLengthCm = data.strokeUnitLengthCm,
        coordinateSpace = data.coordinateSpace,
        pageId = data.pageId,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        return (unsafeField.get(null) as sun.misc.Unsafe).allocateInstance(clazz) as T
    }
}
