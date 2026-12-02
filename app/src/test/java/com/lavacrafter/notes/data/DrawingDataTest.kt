// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DrawingDataTest {
    @Test fun historyPresenceIndexTracksRemoveReplacementAndClear() {
        val data = DrawingData()
        val first = testStroke(1, 0, StrokeCoordinateSpace.DocumentGlobal, RectF(0f, 0f, 10f, 10f))
        val second = first.copy(id = 2)
        val third = first.copy(id = 3)
        data.strokes.add(first); data.strokes.add(second)
        assertEquals(true, data.strokes.containsHistoryStrokeId(1))
        data.strokes.remove(first)
        assertEquals(false, data.strokes.containsHistoryStrokeId(1))
        assertEquals(true, data.strokes.containsHistoryStrokeId(2))
        data.strokes[0] = third
        assertEquals(false, data.strokes.containsHistoryStrokeId(2))
        assertEquals(true, data.strokes.containsHistoryStrokeId(3))
        data.strokes.clear()
        assertEquals(false, data.strokes.containsHistoryStrokeId(3))
    }

    @Test
    fun strokeMutationNotifiesDocumentRevisionOwner() {
        var changes = 0
        val drawingData = DrawingData(onContentChanged = { changes += 1 })

        drawingData.strokes.add(
            testStroke(
                id = 99,
                pageIndex = 0,
                coordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
                bounds = RectF(0f, 0f, 10f, 10f),
            )
        )

        assertEquals(1, changes)
        assertEquals(1L, drawingData.contentRevision)
    }

    @Test
    fun equalReplacementKeepsIndexedSourceInstanceStable() {
        val drawingData = DrawingData()
        val original = testStroke(
            id = 7,
            pageIndex = 0,
            coordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
            bounds = RectF(0f, 0f, 10f, 10f),
        )
        drawingData.strokes.add(original)

        drawingData.strokes[0] = original.copy()

        assertSame(original, drawingData.strokes[0])
        assertSame(original, drawingData.strokesInPage(0).single())
        assertEquals(1L, drawingData.contentRevision)
    }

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
