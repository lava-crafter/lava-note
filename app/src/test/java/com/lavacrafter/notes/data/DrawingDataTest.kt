package com.lavacrafter.notes.data

import android.graphics.Color
import android.graphics.RectF
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.PageLayout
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
    fun strokesInPageFiltersMixedCoordinateSpacesByViewportWhenPageRectProvided() {
        val drawingData = DrawingData()
        val pageLayout = PageLayout.build(
            pageContents = emptyList(),
            defaultPageWidthPx = 100f,
            defaultPageHeightPx = 100f,
            pageGapPx = 10f,
            minimumPageCount = 3,
        )
        val pageRect = requireNotNull(pageLayout.pageRect(2))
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
            bounds = RectF(12f, 232f, 22f, 242f),
        )
        val distantDocumentStroke = testStroke(
            id = 3,
            pageIndex = 2,
            coordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
            bounds = RectF(12f, 288f, 22f, 298f),
        )

        drawingData.strokes.add(pageLocalStroke)
        drawingData.strokes.add(documentStroke)
        drawingData.strokes.add(distantDocumentStroke)

        val visible = drawingData.strokesInPage(
            pageIndex = 2,
            viewportRect = RectF(0f, 220f, 40f, 245f),
            pageRect = pageRect,
        )

        assertEquals(listOf(1, 2), visible.map { it.id })
    }

    @Test
    fun strokesInPageFallsBackToWholePageWhenPageLocalStrokeExistsWithoutPageRect() {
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

    @Test
    fun strokesInPageDoesNotDuplicateStrokeAcrossMultipleCells() {
        val drawingData = DrawingData()
        drawingData.strokes.add(
            testStroke(
                id = 1,
                pageIndex = 0,
                coordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
                bounds = RectF(200f, 200f, 320f, 320f),
            )
        )

        val visible = drawingData.strokesInPage(
            pageIndex = 0,
            viewportRect = RectF(250f, 250f, 260f, 260f),
        )

        assertEquals(listOf(1), visible.map { it.id })
    }

    @Test
    fun replaceAllRebuildsMixedCoordinateIndexes() {
        val drawingData = DrawingData()
        val pageLayout = PageLayout.build(
            pageContents = emptyList(),
            defaultPageWidthPx = 100f,
            defaultPageHeightPx = 100f,
            pageGapPx = 10f,
            minimumPageCount = 3,
        )
        val pageRect = requireNotNull(pageLayout.pageRect(2))

        drawingData.strokes.add(
            testStroke(
                id = 1,
                pageIndex = 2,
                coordinateSpace = StrokeCoordinateSpace.PageLocal,
                bounds = RectF(10f, 10f, 20f, 20f),
            )
        )
        drawingData.strokes.add(
            testStroke(
                id = 2,
                pageIndex = 2,
                coordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
                bounds = RectF(10f, 230f, 20f, 240f),
            )
        )

        drawingData.strokes.replaceAll(
            listOf(
                testStroke(
                    id = 9,
                    pageIndex = 2,
                    coordinateSpace = StrokeCoordinateSpace.PageLocal,
                    bounds = RectF(60f, 60f, 70f, 70f),
                )
            )
        )

        val visible = drawingData.strokesInPage(
            pageIndex = 2,
            viewportRect = RectF(50f, 270f, 80f, 300f),
            pageRect = pageRect,
        )

        assertEquals(listOf(9), visible.map { it.id })
    }

    @Test
    fun stablePageIdQueryUsesSpatialIndexForBothCoordinateSpaces() {
        val drawingData = DrawingData()
        val pageRect = RectF(0f, 220f, 100f, 320f)
        drawingData.strokes.addAll(
            listOf(
                testStroke(1, 2, StrokeCoordinateSpace.PageLocal, RectF(10f, 10f, 20f, 20f), pageId = 42L),
                testStroke(2, 2, StrokeCoordinateSpace.DocumentGlobal, RectF(12f, 232f, 22f, 242f), pageId = 42L),
                testStroke(3, 2, StrokeCoordinateSpace.DocumentGlobal, RectF(12f, 288f, 22f, 298f), pageId = 42L),
            )
        )

        val visible = drawingData.strokesInPage(
            pageId = 42L,
            pageIndexFallback = 2,
            viewportRect = RectF(0f, 220f, 40f, 245f),
            pageRect = pageRect,
        )

        assertEquals(listOf(1, 2), visible.map(Stroke::id))
    }

    @Test
    fun idLookupAndBatchRemovalStayInSyncWithIndexes() {
        val drawingData = DrawingData()
        val first = testStroke(1, 0, StrokeCoordinateSpace.DocumentGlobal, RectF(0f, 0f, 10f, 10f))
        val second = testStroke(2, 0, StrokeCoordinateSpace.DocumentGlobal, RectF(20f, 20f, 30f, 30f))
        drawingData.strokes.addAll(listOf(first, second))

        assertEquals(listOf(first, second), drawingData.strokes.strokesByIds(listOf(1, 2)))
        drawingData.strokes.removeByIds(setOf(1))

        assertEquals(false, drawingData.strokes.containsStrokeId(1))
        assertEquals(listOf(2), drawingData.strokesInPage(0).map(Stroke::id))
    }

    @Test
    fun extremelyLargeSpatialQueryFallsBackToPageBucket() {
        val drawingData = DrawingData()
        drawingData.strokes.add(
            testStroke(1, 0, StrokeCoordinateSpace.DocumentGlobal, RectF(0f, 0f, 10f, 10f))
        )

        val visible = drawingData.strokesInPage(
            pageIndex = 0,
            viewportRect = RectF(-Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE),
        )

        assertEquals(listOf(1), visible.map(Stroke::id))
    }

    private fun testStroke(
        id: Int,
        pageIndex: Int,
        coordinateSpace: StrokeCoordinateSpace,
        bounds: RectF,
        pageId: Long = 0L,
    ): Stroke {
        return Stroke(
            id = id,
            brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
            inkStroke = allocateWithoutConstructor(InkStroke::class.java),
            bounds = bounds,
            points = listOf(StrokePoint(bounds.left, bounds.top, 1f, 0L)),
            pageIndex = pageIndex,
            pageId = pageId,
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
