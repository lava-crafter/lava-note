package com.lavacrafter.notes.data

import android.graphics.Color
import android.graphics.RectF
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DrawingDataTest {
    @Test
    fun strokesInPageFallsBackToWholePageWhenPageLocalStrokeExists() {
        val drawingData = DrawingData()
        val pageLocalStroke = testStroke(
            id = 1,
            pageIndex = 2,
            coordinateSpace = StrokeCoordinateSpace.PageLocal,
            bounds = RectF(10f, 10f, 20f, 20f),
        )
        val documentStroke = testStroke(
            id = 2,
            pageIndex = 2,
            coordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
            bounds = RectF(2000f, 2000f, 2100f, 2100f),
        )

        drawingData.strokes.add(pageLocalStroke)
        drawingData.strokes.add(documentStroke)

        val visible = drawingData.strokesInPage(pageIndex = 2, viewportRect = RectF(0f, 0f, 100f, 100f))

        assertEquals(listOf(1, 2), visible.map { it.id })
    }

    private fun testStroke(
        id: Int,
        pageIndex: Int,
        coordinateSpace: StrokeCoordinateSpace,
        bounds: RectF,
    ): Stroke {
        return Stroke(
            id = id,
            brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
            inkStroke = allocateWithoutConstructor(InkStroke::class.java),
            bounds = bounds,
            points = listOf(StrokePoint(bounds.left, bounds.top, 1f, 0L)),
            pageIndex = pageIndex,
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
