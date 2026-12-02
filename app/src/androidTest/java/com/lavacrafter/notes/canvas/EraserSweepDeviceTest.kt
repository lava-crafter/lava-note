// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import android.graphics.Color
import android.graphics.RectF
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.manager.StrokeManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phase 10 W4: the eraser hit test on real ink meshes (native, so device only). Two eraser samples further apart
 * than the eraser's diameter used to be tested as two circles, skipping a thin stroke between them; a MOVE now
 * sweeps the segment between them.
 */
@RunWith(AndroidJUnit4::class)
class EraserSweepDeviceTest {
    private val page = RectF(0f, 0f, 1_000f, 1_400f)
    private val manager = StrokeManager()

    private fun data(vararg strokes: StrokeData): Pair<DrawingData, CanvasHistoryController> {
        val drawing = DrawingData()
        strokes.forEach { drawing.strokes.add(checkNotNull(manager.buildStrokeFromData(it))) }
        return drawing to CanvasHistoryController(drawing, mutableListOf<ImageObjectData>())
    }

    private fun line(id: Int, x0: Float, y0: Float, x1: Float, y1: Float, width: Float = 2f) = StrokeData(
        id = id,
        points = (0..8).map { i -> PointData(x0 + (x1 - x0) * i / 8f, y0 + (y1 - y0) * i / 8f, 0.7f, i * 8L) },
        color = Color.BLACK,
        width = width,
        toolType = MotionEvent.TOOL_TYPE_STYLUS,
        pageIndex = 0,
    )

    private fun sweep(drawing: DrawingData, history: CanvasHistoryController, x0: Float, y0: Float, x1: Float, y1: Float, r: Float) =
        eraseStrokesAlong(x0, y0, x1, y1, r, 0, drawing, history) { page }.map { it.id }

    @Test
    fun aFastMoveErasesAThinStrokeBetweenTwoSamples() {
        // Stroke 1 crosses the eraser's path between the samples; stroke 2 is beyond the end; stroke 3 runs parallel
        // to the path, 20 units away, well outside the 5-unit radius.
        val (drawing, history) = data(
            line(1, 150f, 300f, 150f, 400f),
            line(2, 400f, 300f, 400f, 400f),
            line(3, 120f, 370f, 280f, 370f),
        )

        // The old test: one circle per sample (DOWN at 100, MOVE at 200) misses stroke 1.
        val circlesOnly = sweep(drawing, history, 100f, 350f, 100f, 350f, 5f) + sweep(drawing, history, 200f, 350f, 200f, 350f, 5f)
        assertTrue("old per-sample circles miss the stroke between samples: $circlesOnly", circlesOnly.isEmpty())

        val swept = sweep(drawing, history, 100f, 350f, 200f, 350f, 5f)
        assertEquals(listOf(1), swept)
        assertEquals(setOf(2, 3), drawing.strokes.map { it.id }.toSet())
    }

    @Test
    fun aDiagonalSweepCatchesAStrokeTheEndpointsMissAndKeepsANearMiss() {
        val (drawing, history) = data(
            line(1, 300f, 280f, 300f, 320f),
            // 12 units off the diagonal from (200,200) to (400,400), radius 6.
            line(2, 258.5f, 241.5f, 268.5f, 241.5f, width = 1f),
        )
        assertEquals(listOf(1), sweep(drawing, history, 200f, 200f, 400f, 400f, 6f))
        assertEquals(setOf(2), drawing.strokes.map { it.id }.toSet())
    }

    @Test
    fun aDownStillErasesWithinTheCircleOnly() {
        val (drawing, history) = data(line(1, 100f, 100f, 100f, 200f), line(2, 130f, 100f, 130f, 200f))
        assertEquals(listOf(1), sweep(drawing, history, 106f, 150f, 106f, 150f, 6f))
        assertEquals(setOf(2), drawing.strokes.map { it.id }.toSet())
    }
}
