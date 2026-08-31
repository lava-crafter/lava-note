package com.lavacrafter.notes.canvas.scene

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.ink.ImageObjectRenderer
import com.lavacrafter.notes.ink.image.ImageRasterBucket
import com.lavacrafter.notes.ink.image.ImageSourceKey
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CanvasDocumentContentViewTest {
    @Test
    fun movedImageSceneRendersAtNewPosition() {
        val context = RuntimeEnvironment.getApplication()
        val noteId = 91_001L
        val source = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.RED)
        }
        val lookups = mutableListOf<Pair<ImageSourceKey, ImageRasterBucket>>()

        val view = CanvasDocumentContentView(context)
        view.setImageRenderer(ImageObjectRenderer(16L * 1024L * 1024L) { sourceKey, bucket ->
            lookups += sourceKey to bucket
            source
        })
        view.layout(0, 0, 120, 120)
        val coordinator = CanvasSceneCoordinator()
        val initialImage = image(x = 10f, y = 10f)
        view.applyScene(snapshot(coordinator, noteId, initialImage))

        val initialFrame = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(initialFrame))
        assertEquals(Color.RED, initialFrame.getPixel(15, 15))

        val movedImage = initialImage.copy(xOnPage = 70f, yOnPage = 60f)
        view.applyScene(snapshot(coordinator, noteId, movedImage))
        val movedFrame = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(movedFrame))

        assertEquals(Color.TRANSPARENT, movedFrame.getPixel(15, 15))
        assertEquals(Color.RED, movedFrame.getPixel(75, 65))
        assertEquals(2, lookups.size)
        assertEquals(lookups.first().first, lookups.last().first)
        assertEquals(lookups.first().second, lookups.last().second)
        initialFrame.recycle()
        movedFrame.recycle()
        source.recycle()
    }

    @Test
    fun contentRevisionDuringViewportPresentationRendersLatestImageSnapshot() {
        val context = RuntimeEnvironment.getApplication()
        val noteId = 91_002L
        val source = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.RED)
        }

        val view = CanvasDocumentContentView(context)
        view.setImageRenderer(ImageObjectRenderer(16L * 1024L * 1024L) { _, _ -> source })
        view.layout(0, 0, 120, 120)
        val coordinator = CanvasSceneCoordinator()
        view.applyScene(snapshot(coordinator, noteId, image(10f, 10f)))

        val presented = snapshot(
            coordinator = coordinator,
            noteId = noteId,
            image = image(70f, 60f),
            isInteracting = true,
        )
        view.applyScene(presented)
        view.setViewportTransformPresentation(presented.viewport.presentationTransform)

        val frame = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(frame))
        assertEquals(Color.TRANSPARENT, frame.getPixel(15, 15))
        assertEquals(Color.RED, frame.getPixel(75, 65))
        frame.recycle()
        source.recycle()
    }

    @Test
    fun liveViewportRendersCachedImageOutsideFrozenSceneViewportBeforeSettle() {
        val context = RuntimeEnvironment.getApplication()
        val noteId = 91_003L
        val source = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.RED)
        }
        val view = CanvasDocumentContentView(context)
        view.setImageRenderer(ImageObjectRenderer(16L * 1024L * 1024L) { _, _ -> source })
        view.layout(0, 0, 240, 120)
        val coordinator = CanvasSceneCoordinator()
        val target = image(130f, 10f)
        view.applyScene(snapshot(coordinator, noteId, target))

        val presented = snapshot(
            coordinator = coordinator,
            noteId = noteId,
            image = target,
            isInteracting = true,
        )
        assertEquals(RectF(0f, 0f, 120f, 120f), presented.viewport.documentRect)
        view.applyScene(presented)

        val frozenFrame = Bitmap.createBitmap(240, 120, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(frozenFrame))
        assertEquals(Color.TRANSPARENT, frozenFrame.getPixel(135, 15))

        view.setVisibleDocumentRect(RectF(120f, 0f, 240f, 120f))
        val liveFrame = Bitmap.createBitmap(240, 120, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(liveFrame))
        assertEquals(Color.RED, liveFrame.getPixel(135, 15))

        frozenFrame.recycle()
        liveFrame.recycle()
        source.recycle()
    }

    private fun snapshot(
        coordinator: CanvasSceneCoordinator,
        noteId: Long,
        image: ImageObjectData,
        isInteracting: Boolean = false,
    ): CanvasSceneSnapshot {
        return coordinator.snapshot(
            CanvasSceneInput(
                noteId = noteId,
                branchId = "main",
                drawingData = DrawingData(),
                layoutRevision = 0L,
                canvasConfig = CanvasConfig(),
                canvasDimensions = null,
                pageLayout = null,
                pageGapPx = 0f,
                pageContents = emptyList(),
                imageObjects = listOf(image),
                mathWidgets = emptyList(),
                noteContentFileStore = null,
                viewportTransform = CanvasViewportTransform(1f, 0f, 0f),
                viewportRect = RectF(0f, 0f, 120f, 120f),
                isInteracting = isInteracting,
            )
        )
    }

    private fun image(x: Float, y: Float): ImageObjectData {
        return ImageObjectData(
            id = 1L,
            pageIndex = 0,
            sourcePath = "images/move-test.png",
            xOnPage = x,
            yOnPage = y,
            width = 20f,
            height = 20f,
        )
    }
}
