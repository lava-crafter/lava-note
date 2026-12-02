// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27, 28, 35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HistoryRasterizerTest {
    @Test
    fun closeIsIdempotentAndRejectsLaterRasterWithoutDrawing() {
        var draws = 0
        val rasterizer = AndroidHistoryRasterizer { _, _, _ -> draws++ }
        rasterizer.close()
        rasterizer.close()

        assertTrue(rasterizer.rasterize(request(false)) { false } is HistoryRasterResult.StaleOrCanceled)
        assertEquals(0, draws)
    }

    @Test
    fun closeFromActiveDrawDefersRetirementUntilTheCallReturns() {
        lateinit var rasterizer: AndroidHistoryRasterizer
        var draws = 0
        val active = AndroidHistoryRasterizer::class.java.getDeclaredField("activeRasterCalls").apply { isAccessible = true }
        rasterizer = AndroidHistoryRasterizer { _, _, _ ->
            draws++
            rasterizer.close()
            assertEquals(1, active.getInt(rasterizer))
        }
        assertTrue(rasterizer.rasterize(request(false)) { false } is HistoryRasterResult.StaleOrCanceled)
        assertEquals(1, draws)
        assertEquals(0, active.getInt(rasterizer))
    }

    @Test
    @Config(sdk = [35])
    fun closeDuringDrawAllowsActiveCallToRetireAndRejectsLaterDraws() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var draws = 0
        val rasterizer = AndroidHistoryRasterizer { _, _, _ ->
            draws++
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
        }
        val result = AtomicReference<HistoryRasterResult>()
        val rasterRequest = request(false)
        val worker = Thread { result.set(rasterizer.rasterize(rasterRequest) { false }) }
        worker.start()
        try {
            assertTrue("worker must enter drawing, result=${result.get()}", entered.await(2, TimeUnit.SECONDS))
            rasterizer.close()
        } finally {
            release.countDown()
            worker.join(5_000)
        }

        assertFalse(worker.isAlive)
        assertTrue(result.get() is HistoryRasterResult.StaleOrCanceled)
        assertEquals(0, AndroidHistoryRasterizer::class.java.getDeclaredField("activeRasterCalls").run {
            isAccessible = true
            getInt(rasterizer)
        })
        assertTrue(rasterizer.rasterize(request(false)) { false } is HistoryRasterResult.StaleOrCanceled)
        assertEquals(1, draws)
    }

    @Test
    @Suppress("DEPRECATION")
    fun capturedCanvasIsDetachedAfterSuccessAndBitmapOwnershipTransfers() {
        var captured: Canvas? = null
        val result = AndroidHistoryRasterizer { canvas, _, _ ->
            captured = canvas
            canvas.drawColor(Color.BLUE)
        }
            .rasterize(request(false)) { false } as HistoryRasterResult.Success

        val bitmap = result.bitmap!!
        try {
            assertTrue(bitmap.isMutable)
            assertFalse(bitmap.isRecycled)
            assertEquals(0, captured!!.width)
            assertEquals(Color.BLUE, bitmap.getPixel(40, 80))
            captured!!.drawColor(Color.RED)
            assertEquals(Color.BLUE, bitmap.getPixel(40, 80))
        } finally { bitmap.recycle() }
    }

    @Test
    @Suppress("DEPRECATION")
    fun capturedCanvasIsDetachedAndCanceledBitmapIsRecycled() {
        var captured: Canvas? = null
        var capturedBitmap: Bitmap? = null
        var checks = 0
        val result = AndroidHistoryRasterizer { canvas, _, _ ->
            captured = canvas
            capturedBitmap = Canvas::class.java.getDeclaredField("mBitmap").run {
                isAccessible = true
                get(canvas) as Bitmap
            }
            canvas.drawColor(Color.BLUE)
        }.rasterize(request(false)) {
            checks++
            checks > 2
        }

        assertTrue(result is HistoryRasterResult.StaleOrCanceled)
        assertEquals(0, captured!!.width)
        assertTrue(capturedBitmap!!.isRecycled)
        captured!!.drawColor(Color.RED)
        assertTrue(checks >= 3)
    }

    @Test
    @Suppress("DEPRECATION")
    fun canvasAndRendererMatricesStayAlignedAcrossPlatformRenderPaths() {
        listOf(false, true).forEach { invertYAxis ->
            val observed = mutableListOf<Pair<Matrix, Matrix>>()
            val rasterizer = AndroidHistoryRasterizer { canvas, _, strokeToScreen ->
                observed += Matrix(canvas.matrix) to Matrix(strokeToScreen)
            }
            val request = request(invertYAxis)

            val result = rasterizer.rasterize(request) { false }

            assertTrue(result is HistoryRasterResult.Success)
            assertEquals(setOf(1, 2), (result as HistoryRasterResult.Success).renderedStrokeIds)
            assertEquals(2, observed.size)
            observed.forEach { (canvasMatrix, strokeToScreen) ->
                assertMatrixEquals(strokeToScreen, canvasMatrix)
            }
            result.bitmap?.recycle()
        }
    }

    private fun request(invertYAxis: Boolean): HistoryRasterRequest {
        val content = HistoryContentIdentity(
            noteId = 1L,
            branchId = "main",
            sourceInstanceId = 1,
            contentRevision = 1L,
            hiddenStrokeIds = emptyList(),
            geometrySignature = 1,
        )
        val pageIdentity = HistoryPageIdentity(
            content = content,
            pageId = 7L,
            pageIndex = 0,
            documentRect = HistoryRect(50f, 100f, 150f, 200f),
        )
        val page = HistoryPageSnapshot(
            identity = pageIdentity,
            strokes = listOf(
                snapshot(1, StrokeCoordinateSpace.DocumentGlobal, HistoryRect(60f, 110f, 80f, 130f)),
                snapshot(2, StrokeCoordinateSpace.PageLocal, HistoryRect(60f, 110f, 80f, 130f)),
            ),
        )
        return HistoryRasterRequest(
            key = HistoryBaseKey(pageIdentity, HistoryScaleBucketId(2_000)),
            page = page,
            renderDocumentRect = HistoryRect(40f, 80f, 160f, 220f),
            coreDocumentRect = HistoryRect(40f, 80f, 160f, 220f),
            widthPx = 240,
            heightPx = 280,
            coreBitmapRect = HistoryPixelRect(0, 0, 240, 280),
            renderScale = 2f,
            priority = HistoryRasterPriority.VISIBLE_BASE,
            completionStamp = HistoryCompletionStamp(
                anchorGeneration = 1L,
                sceneGeneration = 1L,
                contentRevision = 1L,
                noteId = 1L,
                branchId = "main",
                reuseContextSignature = "test",
            ),
            invertYAxis = invertYAxis,
        )
    }

    private fun snapshot(
        id: Int,
        coordinateSpace: StrokeCoordinateSpace,
        documentBounds: HistoryRect,
    ): HistoryStrokeSnapshot = HistoryStrokeSnapshot(
        stroke = Stroke(
            id = id,
            brush = Brush(type = ToolType.PEN, color = android.graphics.Color.BLACK, size = 4f),
            inkStroke = allocateWithoutConstructor(InkStroke::class.java),
            bounds = RectF(10f, 10f, 30f, 30f),
            points = emptyList(),
            pageIndex = 0,
            coordinateSpace = coordinateSpace,
        ),
        documentBounds = documentBounds,
    )

    private fun assertMatrixEquals(expected: Matrix, actual: Matrix) {
        val expectedValues = FloatArray(9).also(expected::getValues)
        val actualValues = FloatArray(9).also(actual::getValues)
        expectedValues.indices.forEach { index ->
            assertEquals("matrix[$index]", expectedValues[index], actualValues[index], 0.0001f)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        return (unsafeField.get(null) as sun.misc.Unsafe).allocateInstance(clazz) as T
    }
}
