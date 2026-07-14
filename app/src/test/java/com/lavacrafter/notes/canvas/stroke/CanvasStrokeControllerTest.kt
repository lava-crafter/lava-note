package com.lavacrafter.notes.canvas.stroke

import android.graphics.Color
import android.graphics.RectF
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasStrokeControllerTest {
    @Test
    fun canonicalCommittedStrokePrefersPendingPageLocalStroke() {
        val pendingStroke = testStroke(
            id = 7,
            coordinateSpace = StrokeCoordinateSpace.PageLocal,
            bounds = RectF(10f, 20f, 40f, 60f),
        )
        val sdkStroke = testStroke(
            id = 7,
            coordinateSpace = StrokeCoordinateSpace.PageLocal,
            bounds = RectF(1010f, 2020f, 1040f, 2060f),
        )

        val committed = canonicalCommittedStroke(pendingStroke, sdkStroke)

        assertSame(pendingStroke, committed)
        assertRectEquals(RectF(10f, 20f, 40f, 60f), committed.bounds)
    }

    @Test
    fun canonicalCommittedStrokeKeepsSdkInkStrokeForDocumentGlobalStroke() {
        val pendingStroke = testStroke(
            id = 9,
            coordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
            bounds = RectF(1f, 2f, 3f, 4f),
        )
        val sdkStroke = testStroke(
            id = 9,
            coordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
            bounds = RectF(100f, 200f, 300f, 400f),
        )

        val committed = canonicalCommittedStroke(pendingStroke, sdkStroke)

        assertSame(sdkStroke.inkStroke, committed.inkStroke)
        assertRectEquals(RectF(1f, 2f, 3f, 4f), committed.bounds)
    }

    private fun assertRectEquals(expected: RectF, actual: RectF?) {
        requireNotNull(actual)
        assertEquals(expected.left, actual.left, 0.001f)
        assertEquals(expected.top, actual.top, 0.001f)
        assertEquals(expected.right, actual.right, 0.001f)
        assertEquals(expected.bottom, actual.bottom, 0.001f)
    }

    private fun testStroke(
        id: Int,
        coordinateSpace: StrokeCoordinateSpace,
        bounds: RectF,
    ): Stroke {
        return Stroke(
            id = id,
            brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
            inkStroke = allocateWithoutConstructor(InkStroke::class.java),
            bounds = bounds,
            points = listOf(StrokePoint(bounds.left, bounds.top, 1f, 0L)),
            pageIndex = 2,
            coordinateSpace = coordinateSpace,
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null) as sun.misc.Unsafe
        return unsafe.allocateInstance(clazz) as T
    }
}
