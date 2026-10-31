package com.lavacrafter.notes.ink.history

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.util.Size
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.ink.HistoryViewportInteraction
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.ink.PageBackgroundRenderer
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Phase 7 §17.39 (P7-D3): across a 6.75 -> 10 pinch and a programmatic reset to 6.75, display
 * protection must follow what is drawn. Before P7-D3 every proof fell short of exact, so
 * replaced fallbacks stayed pinned (42 MiB protected for a 15 MiB view after the reset).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HistoryPinchResidencyTest {
    private val width = 1280
    private val height = 800
    private val cx = 300f
    private val cy = 400f

    @Test
    fun pinchAndResetProtectOnlyTheDrawnTargetSetAndKeepFinerTilesForReuse() {
        val background = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val data = DrawingData().apply {
            var id = 1
            for (x in 0 until 30) for (y in 0 until 40) strokes.add(stroke(id++, 20f * x, 20f * y))
        }
        val renderer = BaseHighInkHistoryRenderer(512L shl 20, 512L shl 20,
            rasterizer = HistoryRasterizer { request, canceled ->
                if (canceled()) HistoryRasterResult.StaleOrCanceled
                else HistoryRasterResult.Success(Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888),
                    request.page.strokesById.keys)
            })
        val coordinator = renderer.javaClass.getDeclaredField("coordinator").run { isAccessible = true; get(renderer) }
            as HistoryRenderCoordinator
        fun step(scale: Float, zoom: Boolean): List<HistoryBitmapSnapshot<HistoryHighKey>> {
            val s = state(data, background, scale, zoom)
            renderer.prepare(s)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            repeat(2) {
                val frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                renderer.render(Canvas(frame), s)
                frame.recycle()
            }
            val presentation = coordinator.highPresentation()
            assertTrue("scale $scale: replaced fallbacks retire, kept ${presentation.fallbackKeys}", presentation.fallbackKeys.isEmpty())
            val currentBytes = presentation.currentKeys.mapNotNull(coordinator::getHigh).sumOf { it.allocationBytes }
            assertTrue("scale $scale: protected ${coordinator.displayProtectedBytes()} > drawn current $currentBytes",
                coordinator.displayProtectedBytes() <= currentBytes)
            val page = presentation.currentKeys.first().pageIdentity
            return coordinator.highCoverage(page, HistoryRect(-1e6f, -1e6f, 1e6f, 1e6f))
        }
        try {
            step(6.75f, zoom = false)
            for (s in listOf(7.09f, 7.447f, 7.822f, 8.216f, 8.63f, 9.064f, 9.521f)) step(s, zoom = true)
            step(10f, zoom = false)
            val afterReset = step(6.75f, zoom = false)
            assertTrue("finer tiles stay resident as reclaimable cache for a return",
                afterReset.any { it.key.scaleBucket == HistoryScaleBucketId(10_000) })
        } finally {
            renderer.close()
            background.close()
        }
    }

    private fun eventually(timeoutMs: Long = 5_000L, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(5L)
        }
        return condition()
    }

    private fun state(data: DrawingData, background: PageBackgroundRenderer, scale: Float, zoom: Boolean): InkHistoryRenderState {
        val left = cx - width / (2 * scale)
        val top = cy - height / (2 * scale)
        return InkHistoryRenderState(
            drawingData = data,
            hiddenStrokeIds = emptySet(),
            canvasConfig = CanvasConfig(),
            canvasDimensions = Size(width, height),
            pageLayout = null,
            pageGapPx = 0f,
            viewportTransform = CanvasViewportTransform(scale, -left * scale, -top * scale),
            viewportRect = RectF(left, top, left + width / scale, top + height / scale),
            isInteracting = zoom,
            viewportInteraction = if (zoom) HistoryViewportInteraction.Zoom else HistoryViewportInteraction.Settled,
            stableRenderScale = scale,
            rasterTargetScale = scale,
            highRequiredWhileMoving = true,
            sceneGeneration = 1L,
            contentRevision = data.contentRevision,
            noteId = 1L,
            activeBranchId = "main",
            pageBackgroundRenderer = background,
            renderPageBackgrounds = false,
            historyCoverageReuseContextSignature = "test",
        )
    }

    private fun stroke(id: Int, x: Float, y: Float) = Stroke(
        id = id,
        brush = Brush(type = ToolType.PEN, color = android.graphics.Color.BLACK, size = 4f),
        inkStroke = allocateWithoutConstructor(InkStroke::class.java),
        bounds = RectF(x, y, x + 10f, y + 10f),
        points = listOf(StrokePoint(x, y, 1f, 0L), StrokePoint(x + 10f, y + 10f, 1f, 8L)),
        pageIndex = 0,
        coordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        return (unsafeField.get(null) as sun.misc.Unsafe).allocateInstance(clazz) as T
    }
}
