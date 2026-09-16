package com.lavacrafter.notes.ink.history

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RectF
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
