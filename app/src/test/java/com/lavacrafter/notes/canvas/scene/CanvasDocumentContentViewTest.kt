// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.scene

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.ink.ImageObjectRenderer
import com.lavacrafter.notes.ink.image.ImageBitmapSnapshot
import com.lavacrafter.notes.ink.image.ImageBitmapLease
import com.lavacrafter.notes.ink.image.ImageRasterBucket
import com.lavacrafter.notes.ink.image.ImageRasterKey
import com.lavacrafter.notes.ink.image.ImageSourceKey
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.LineRepresentation
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import android.app.Activity
import android.os.Looper
import org.robolectric.Shadows.shadowOf
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CanvasDocumentContentViewTest {
    @Test
    fun ordinaryOffscreenMathIsCulledBeforeRendererButUnboundedFunctionContentIsPreserved() {
        val viewport = RectF(0f, 0f, 100f, 100f)
        val offscreenBounds = RectF(200f, 200f, 300f, 300f)
        val ordinary = MathWidget(id = 1L, bounds = offscreenBounds)
        val unboundedLine = MathWidget(
            id = 2L,
            bounds = offscreenBounds,
            gridVisible = false,
            axisVisible = false,
            backgroundColor = Color.TRANSPARENT,
            geoObjects = listOf(
                GeoObject.LineSegment(
                    startX = 0.0,
                    startY = 0.0,
                    endX = 1.0,
                    endY = 1.0,
                    representation = LineRepresentation.LINE,
                )
            ),
        )

        assertTrue(!shouldEnterMathRenderer(ordinary, viewport))
        assertTrue(shouldEnterMathRenderer(unboundedLine, viewport))
    }

    @Test
    fun rotatedPointWidgetIsVisibleWhenOnlyRotatedProtrusionIntersectsViewport() {
        val widget = MathWidget(
            id = 3L,
            bounds = RectF(100f, 100f, 200f, 200f),
            contentViewport = RectF(0f, 0f, 100f, 100f),
            rotationDegrees = 45f,
            gridVisible = false,
            axisVisible = false,
            backgroundColor = Color.TRANSPARENT,
            geoObjects = listOf(GeoObject.Point(x = 50.0, y = 50.0)),
        )
        val viewport = RectF(80f, 145f, 90f, 155f)

        assertTrue(!RectF.intersects(widget.bounds, viewport))
        assertTrue(shouldEnterMathRenderer(widget, viewport))
    }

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
            imageSnapshot(sourceKey, bucket, source)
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
        view.setImageRenderer(ImageObjectRenderer(16L * 1024L * 1024L) { sourceKey, bucket ->
            imageSnapshot(sourceKey, bucket, source)
        })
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
    fun liveViewportRendersCachedImageEnteringFromOutsideFrozenViewportBeforeSettle() {
        val context = RuntimeEnvironment.getApplication()
        val noteId = 91_003L
        val source = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.RED)
        }
        val view = CanvasDocumentContentView(context)
        view.setImageRenderer(ImageObjectRenderer(16L * 1024L * 1024L) { sourceKey, bucket ->
            imageSnapshot(sourceKey, bucket, source)
        })
        view.layout(0, 0, 120, 120)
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

        val frozenFrame = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(frozenFrame))
        assertEquals(Color.TRANSPARENT, frozenFrame.getPixel(15, 15))

        view.setVisibleDocumentRect(RectF(120f, 0f, 240f, 120f))
        view.setViewportTransformPresentation(
            CanvasViewportTransform(
                scale = 1f,
                offsetX = -120f,
                offsetY = 0f,
                screenOriginDocumentX = 120.0,
                screenOriginDocumentY = 0.0,
            ),
        )
        val liveFrame = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(liveFrame))
        assertEquals(Color.RED, liveFrame.getPixel(15, 15))

        frozenFrame.recycle()
        liveFrame.recycle()
        source.recycle()
    }

    @Test
    fun liveImageDisplayScaleSelectsZoomBucketWithoutChangingSceneTransform() {
        val context = RuntimeEnvironment.getApplication()
        val noteId = 91_004L
        val source = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val requestedBuckets = mutableListOf<ImageRasterBucket>()
        val view = CanvasDocumentContentView(context)
        view.setImageRenderer(ImageObjectRenderer(16L * 1024L * 1024L) { sourceKey, bucket ->
            requestedBuckets += bucket
            imageSnapshot(sourceKey, bucket, source)
        })
        view.layout(0, 0, 240, 240)
        view.applyScene(snapshot(CanvasSceneCoordinator(), noteId, image(20f, 20f).copy(width = 100f, height = 100f)))

        view.setImageDisplayScale(2f)
        view.draw(Canvas(Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888)))

        assertTrue(requestedBuckets.single().maxDimensionPx >= 200)
        source.recycle()
    }

    /**
     * #165: the surface layer feeds the live viewport to this view from the Compose update, which runs
     * in the frame's animation callback before its traversal. The background layer invalidates there
     * for the same traversal (Phase 7 P7-E, record §17.10); a posted invalidation would redraw images
     * one vsync after the PDF and ink layers have moved, so images visibly lag behind the page.
     */
    @Test
    fun viewportChangesInvalidateForTheCurrentTraversal() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = CanvasDocumentContentView(activity)
        activity.setContentView(view)
        val coordinator = CanvasSceneCoordinator()
        view.applyScene(snapshot(coordinator, 91_005L, image(10f, 10f), isInteracting = true))
        shadowOf(Looper.getMainLooper()).idle()

        fun assertInvalidatedNow(step: String, change: () -> Unit) {
            shadowOf(view).clearWasInvalidated()
            change()
            // No looper idle: a posted invalidation has not reached the view yet.
            assertTrue("$step must invalidate for the current traversal", shadowOf(view).wasInvalidated())
        }

        assertInvalidatedNow("presentation transform") {
            view.setViewportTransformPresentation(CanvasViewportTransform(1f, -40f, -30f))
        }
        assertInvalidatedNow("visible document rect") {
            view.setVisibleDocumentRect(RectF(40f, 30f, 160f, 150f))
        }
        assertInvalidatedNow("image display scale") {
            view.setImageDisplayScale(1.5f)
        }
        assertInvalidatedNow("settled scene") {
            view.applyScene(snapshot(coordinator, 91_005L, image(11f, 10f)))
        }
        assertInvalidatedNow("presentation cleared on settle") {
            view.setViewportTransformPresentation(null)
        }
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
                sceneContentRevision = image.xOnPage.toLong(),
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

    private fun imageSnapshot(
        sourceKey: ImageSourceKey,
        bucket: ImageRasterBucket,
        bitmap: Bitmap,
    ) = ImageBitmapLease.unmanaged(
        ImageBitmapSnapshot(
            key = ImageRasterKey(sourceKey, bucket),
            bitmap = bitmap,
            sourceWidthPx = bitmap.width,
            sourceHeightPx = bitmap.height,
            isFullSource = true,
        ),
    )
}
