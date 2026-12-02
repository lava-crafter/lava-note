// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import android.graphics.Color
import android.graphics.RectF
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Random

/**
 * Phase 8B C3: the eraser tests only the strokes `eraserCandidateStrokes` returns instead of the whole page. The
 * per-stroke test (bounds against the circle, then the ink shape) is unchanged, so what matters is that every stroke
 * that test can still select stays in the candidate list, in the old (page) order.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EraserCandidateStrokesTest {
    private val pageRects = mapOf(
        0 to RectF(0f, 0f, 600f, 840f),
        1 to RectF(0f, 900f, 600f, 1740f),
    )

    /** What `eraseStrokesAlong` does for a DOWN before the ink-shape test: skip a stroke only when it has bounds that miss the circle. */
    private fun reachesShapeTest(stroke: Stroke, x: Float, y: Float, radius: Float): Boolean {
        val bounds = StrokeSpaceHelper.strokeBoundsInDocument(stroke, pageRects[stroke.pageIndex]) ?: return true
        if (radius <= 0f) return bounds.contains(x, y)
        val dx = x.coerceIn(bounds.left, bounds.right) - x
        val dy = y.coerceIn(bounds.top, bounds.bottom) - y
        return dx * dx + dy * dy <= radius * radius
    }

    @Test
    fun candidatesKeepEveryStrokeTheShapeTestCanSelectInPageOrder() {
        val random = Random(8_002L)
        val data = DrawingData()
        var nextId = 1
        repeat(1_800) {
            data.strokes.add(randomStroke(random, nextId++))
        }
        // Removals and a later batch exercise the index after churn.
        val doomed = data.strokes.filter { random.nextInt(5) == 0 }
        doomed.forEach { data.strokes.remove(it) }
        repeat(300) { data.strokes.add(randomStroke(random, nextId++)) }

        var checked = 0
        var narrowed = 0
        for (pageIndex in 0..1) {
            val page = data.strokesInPage(pageIndex).toList()
            repeat(400) {
                val onCellBorder = random.nextInt(3) == 0
                val x = if (onCellBorder) 256f * random.nextInt(3) else random.nextFloat() * 620f - 10f
                val y = pageRects.getValue(pageIndex).top +
                    if (onCellBorder) 256f * random.nextInt(4) else random.nextFloat() * 860f - 10f
                val radius = listOf(0f, 0.5f, 6f, 24f, 60f, 300f)[random.nextInt(6)]
                val candidates = eraserCandidateStrokes(data, pageIndex, x, y, radius, pageRects[pageIndex])
                val expected = page.filter { reachesShapeTest(it, x, y, radius) }.map { it.id }
                val actual = candidates.filter { reachesShapeTest(it, x, y, radius) }.map { it.id }
                assertEquals("page $pageIndex query ($x,$y,r=$radius)", expected, actual)
                assertEquals("no stroke twice", candidates.size, candidates.map { it.id }.toSet().size)
                checked += 1
                if (candidates.size < page.size) narrowed += 1
            }
        }
        assertEquals(800, checked)
        assertTrue("the index must actually narrow most queries ($narrowed of $checked)", narrowed > checked / 2)
    }

    @Test
    fun strokeOverhangingThePageEdgeIsStillACandidateWhenTheEraserOnlyTouchesTheOverhang() {
        val data = DrawingData()
        val pageRect = pageRects.getValue(0)
        // Page-local bounds reaching 30 units left of the page, straddling the left edge.
        data.strokes.add(stroke(1, 0, StrokeCoordinateSpace.PageLocal, RectF(-30f, 100f, 40f, 120f)))
        data.strokes.add(stroke(2, 0, StrokeCoordinateSpace.PageLocal, RectF(500f, 700f, 520f, 720f)))
        val candidates = eraserCandidateStrokes(data, 0, -25f, 110f, 6f, pageRect)
        assertTrue(1 in candidates.map { it.id })
    }

    @Test
    fun pageLocalStrokesWithoutAPageRectFallBackToTheWholePage() {
        val data = DrawingData()
        data.strokes.add(stroke(1, 0, StrokeCoordinateSpace.PageLocal, RectF(10f, 10f, 20f, 20f)))
        data.strokes.add(stroke(2, 0, StrokeCoordinateSpace.DocumentGlobal, RectF(2000f, 2000f, 2100f, 2100f)))
        assertEquals(listOf(1, 2), eraserCandidateStrokes(data, 0, 15f, 15f, 5f, null).map { it.id })
    }

    @Test
    fun strokesWithoutBoundsAreAlwaysCandidates() {
        val data = DrawingData()
        data.strokes.add(stroke(1, 0, StrokeCoordinateSpace.DocumentGlobal, null, points = emptyList()))
        data.strokes.add(stroke(2, 0, StrokeCoordinateSpace.DocumentGlobal, RectF(500f, 500f, 510f, 510f)))
        assertEquals(listOf(1), eraserCandidateStrokes(data, 0, 10f, 10f, 5f, pageRects[0]).map { it.id })
    }

    @Test
    fun denseFixtureShapedPageNarrowsToACellNeighbourhood() {
        val data = DrawingData()
        var id = 1
        // Same shape as the joint dense fixture: about 10,000 short strokes on one page, 50 columns x 30 rows of sites.
        repeat(50) { column ->
            repeat(30) { row ->
                repeat(7) { k ->
                    val left = 40f + column * 10f + k
                    val top = 60f + row * 20f
                    data.strokes.add(stroke(id++, 0, StrokeCoordinateSpace.DocumentGlobal, RectF(left, top, left + 4f, top + 6f)))
                }
            }
        }
        val candidates = eraserCandidateStrokes(data, 0, 300f, 300f, 12f, pageRects[0])
        // Phase 8C ③b: only the strokes whose bounds touch the 26-unit query square, not the whole cell.
        assertTrue("candidates ${candidates.size} of ${data.strokes.size}", candidates.size < 100)
        assertTrue(candidates.any { reachesShapeTest(it, 300f, 300f, 12f) })
    }

    /**
     * Phase 8C §7.4 (③b): a stroke with finite bounds is a candidate exactly when those bounds touch the query square
     * (the circle's square widened by one unit, edges inclusive). Strokes without bounds stay candidates as before:
     * with no points they are in every result; with points they come from the cells their points reach.
     */
    @Test
    fun candidatesAreTheStrokesWhoseBoundsTouchTheQuerySquareInPageOrder() {
        val random = Random(8_003L)
        val data = DrawingData()
        var nextId = 1
        repeat(1_800) { data.strokes.add(randomStroke(random, nextId++)) }
        data.strokes.filter { random.nextInt(5) == 0 }.forEach { data.strokes.remove(it) }
        repeat(300) { data.strokes.add(randomStroke(random, nextId++)) }

        for (pageIndex in 0..1) {
            val pageRect = pageRects.getValue(pageIndex)
            val page = data.strokesInPage(pageIndex).toList()
            repeat(400) {
                val onCellBorder = random.nextInt(3) == 0
                val x = if (onCellBorder) 256f * random.nextInt(3) else random.nextFloat() * 620f - 10f
                val y = pageRect.top + if (onCellBorder) 256f * random.nextInt(4) else random.nextFloat() * 860f - 10f
                val radius = listOf(0f, 0.5f, 6f, 24f, 60f, 300f)[random.nextInt(6)]
                val margin = radius + 1f
                val query = RectF(x - margin, y - margin, x + margin, y + margin)
                val actual = eraserCandidateStrokes(data, pageIndex, x, y, radius, pageRect)
                val required = page.filter { stroke ->
                    val own = stroke.bounds ?: return@filter stroke.points.isEmpty()
                    val document = if (stroke.coordinateSpace == StrokeCoordinateSpace.PageLocal)
                        RectF(own).apply { offset(pageRect.left, pageRect.top) } else own
                    !(document.right < query.left || document.left > query.right ||
                        document.bottom < query.top || document.top > query.bottom)
                }
                val actualIds = actual.map { it.id }
                assertEquals("page order", page.map { it.id }.filter { it in actualIds.toSet() }, actualIds)
                assertTrue("every touching stroke ($x,$y,r=$radius)", actualIds.containsAll(required.map { it.id }))
                val extra = actual.filter { it.id !in required.map(Stroke::id).toSet() }
                assertTrue("only point-bounded or unindexed strokes may be extra: ${extra.map { "${it.id}:${it.bounds}" }}",
                    extra.all { (it.bounds == null && it.points.isNotEmpty()) || isUnindexed(it.bounds!!) })
            }
        }
    }

    @Test
    fun strokesWithNonFiniteBoundsAreCandidatesEverywhere() {
        val data = DrawingData()
        data.strokes.add(stroke(1, 0, StrokeCoordinateSpace.DocumentGlobal, RectF(Float.NaN, 10f, 20f, 20f)))
        data.strokes.add(stroke(2, 0, StrokeCoordinateSpace.PageLocal, RectF(0f, 0f, Float.POSITIVE_INFINITY, 5f)))
        data.strokes.add(stroke(3, 0, StrokeCoordinateSpace.DocumentGlobal, RectF(500f, 500f, 510f, 510f)))
        assertEquals(listOf(1, 2), eraserCandidateStrokes(data, 0, 300f, 700f, 5f, pageRects[0]).map { it.id })
    }

    @Test
    fun touchingTheQuerySquareAtAnEdgeIsACandidate() {
        val data = DrawingData()
        // The eraser at (100, 100), r 9: the query square is 90..110.
        data.strokes.add(stroke(1, 0, StrokeCoordinateSpace.DocumentGlobal, RectF(110f, 95f, 120f, 100f)))
        data.strokes.add(stroke(2, 0, StrokeCoordinateSpace.DocumentGlobal, RectF(110.01f, 100f, 120f, 105f)))
        data.strokes.add(stroke(3, 0, StrokeCoordinateSpace.PageLocal, RectF(80f, 110f, 90f, 120f)))
        assertEquals(listOf(1, 3), eraserCandidateStrokes(data, 0, 100f, 100f, 9f, pageRects[0]).map { it.id })
    }

    /** Mirrors PageIndexedStrokeList.cellKeysForBounds: a zero-size box on a cell edge reaches no cell and goes unindexed. */
    private fun isUnindexed(bounds: RectF): Boolean =
        kotlin.math.floor((bounds.right - 0.0001f) / 256f) < kotlin.math.floor(bounds.left / 256f) ||
            kotlin.math.floor((bounds.bottom - 0.0001f) / 256f) < kotlin.math.floor(bounds.top / 256f)

    private fun randomStroke(random: Random, id: Int): Stroke {
        val pageIndex = random.nextInt(2)
        val space = if (random.nextInt(3) == 0) StrokeCoordinateSpace.PageLocal else StrokeCoordinateSpace.DocumentGlobal
        val pageRect = pageRects.getValue(pageIndex)
        val width = listOf(0f, 3f, 12f, 80f, 260f, 256f)[random.nextInt(6)]
        val height = listOf(0f, 3f, 12f, 80f, 256f)[random.nextInt(5)]
        val aligned = random.nextInt(4) == 0
        val left = if (aligned) 256f * random.nextInt(3) else random.nextFloat() * 600f - 20f
        val top = if (aligned) 256f * random.nextInt(4) else random.nextFloat() * 840f - 20f
        val local = RectF(left, top, left + width, top + height)
        val bounds = if (space == StrokeCoordinateSpace.PageLocal) local else
            RectF(local).apply { offset(pageRect.left, pageRect.top) }
        return when (random.nextInt(12)) {
            0 -> stroke(id, pageIndex, space, null, points = emptyList())
            1 -> stroke(id, pageIndex, space, null, points = listOf(StrokePoint(local.left, local.top, 1f, 0L),
                StrokePoint(local.right, local.bottom, 1f, 1L)).map {
                if (space == StrokeCoordinateSpace.PageLocal) it else it.copy(x = it.x + pageRect.left, y = it.y + pageRect.top)
            })
            else -> stroke(id, pageIndex, space, bounds)
        }
    }

    private fun stroke(
        id: Int,
        pageIndex: Int,
        space: StrokeCoordinateSpace,
        bounds: RectF?,
        points: List<StrokePoint> = bounds?.let { listOf(StrokePoint(it.left, it.top, 1f, 0L)) } ?: emptyList(),
    ): Stroke = Stroke(
        id = id,
        brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
        inkStroke = allocateWithoutConstructor(InkStroke::class.java),
        bounds = bounds,
        points = points,
        pageIndex = pageIndex,
        coordinateSpace = space,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        return (unsafeField.get(null) as sun.misc.Unsafe).allocateInstance(clazz) as T
    }
}
