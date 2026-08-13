package com.lavacrafter.notes

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.os.SystemClock
import android.util.Size
import android.view.View
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageContentType
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.ink.HistoryTileFrameDiagnostics
import com.lavacrafter.notes.ink.HistoryPrefetchInteractionHint
import com.lavacrafter.notes.ink.HistoryViewportInteraction
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.ink.InkHistoryRenderer
import com.lavacrafter.notes.ink.shouldSuppressNewHistoryTileRenders
import com.lavacrafter.notes.ink.pdf.PdfBitmapCacheKey
import com.lavacrafter.notes.ink.pdf.PdfPageIdentity
import com.lavacrafter.notes.ink.pdf.PdfRenderQuality
import com.lavacrafter.notes.ink.pdf.PdfRenderRequestClass
import com.lavacrafter.notes.ink.pdf.PdfSnapshotCachedEvent
import com.lavacrafter.notes.ink.pdf.PdfSourceRevision
import com.lavacrafter.notes.ink.pdf.isSpeculative
import com.lavacrafter.notes.canvas.render.CanvasRenderContext
import com.lavacrafter.notes.canvas.render.CanvasRenderEvent
import com.lavacrafter.notes.canvas.render.CanvasViewportMotionSnapshot
import com.lavacrafter.notes.canvas.render.CanvasViewportMotionState
import com.lavacrafter.notes.canvas.scene.CanvasSceneCoordinator
import com.lavacrafter.notes.canvas.scene.CanvasSceneInput
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasFormat
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryCanvasViewTest {
    @Test
    fun inactiveRuntimeDoesNotRenderUntilReactivated() {
        var renderCount = 0
        val view = testHistoryCanvasView(
            historyRenderer = FakeHistoryRenderer { renderCount += 1 },
        )
        view.layout(0, 0, 4, 4)
        val canvas = Canvas(Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888))

        view.setRenderingActive(false)
        invokePrivate(view, "onDraw", Canvas::class.java, canvas)
        assertEquals(0, renderCount)

        view.setRenderingActive(true)
        invokePrivate(view, "onDraw", Canvas::class.java, canvas)
        assertEquals(1, renderCount)
    }

    @Test
    fun defaultLayerTypeIsNotForcedSoftware() {
        val view = testHistoryCanvasView()

        assertNotEquals(View.LAYER_TYPE_SOFTWARE, view.layerType)
    }

    @Test
    fun drawClearsFullViewBoundsWhenRendererDrawsNothing() {
        val events = mutableListOf<String>()
        val clearRects = mutableListOf<RectF>()
        val view = testHistoryCanvasView(
            historyRenderer = FakeHistoryRenderer {
                events += "render"
            }
        )
        view.canvasDimensions = Size(2, 4)
        view.setViewportTransform(CanvasViewportTransform(scale = 1f, offsetX = 2f, offsetY = 0f))
        view.layout(0, 0, 4, 4)

        val canvas = RecordingCanvas(
            bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888),
            events = events,
            clearRects = clearRects,
        )

        invokePrivate(view, "onDraw", Canvas::class.java, canvas)

        assertEquals(listOf(RectF(0f, 0f, 4f, 4f)), clearRects)
        assertEquals(listOf("clear", "render"), events)
    }

    @Test
    fun drawPreservesContentsDuringCacheOnlyFrameWhenRendererDrawsNothing() {
        val events = mutableListOf<String>()
        val clearRects = mutableListOf<RectF>()
        val view = testHistoryCanvasView(
            historyRenderer = FakeHistoryRenderer {
                events += "render"
            }
        )
        view.canvasDimensions = Size(4, 4)
        view.viewportRect = RectF(0f, 0f, 4f, 4f)
        view.setInteracting(true)
        view.layout(0, 0, 4, 4)

        val canvas = RecordingCanvas(
            bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888),
            events = events,
            clearRects = clearRects,
        )

        invokePrivate(view, "onDraw", Canvas::class.java, canvas)

        assertEquals(emptyList<RectF>(), clearRects)
        assertEquals(listOf("render"), events)
    }

    @Test
    fun drawAvoidsClearDuringCacheOnlyFrameWhenPageBackgroundsDisabled() {
        val events = mutableListOf<String>()
        val clearRects = mutableListOf<RectF>()
        val view = testHistoryCanvasView(
            historyRenderer = FakeHistoryRenderer {
                events += "render"
            }
        )
        view.renderPageBackgrounds = false
        view.canvasDimensions = Size(4, 4)
        view.viewportRect = RectF(0f, 0f, 4f, 4f)
        view.setInteracting(true)
        view.layout(0, 0, 4, 4)

        val canvas = RecordingCanvas(
            bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888),
            events = events,
            clearRects = clearRects,
        )

        invokePrivate(view, "onDraw", Canvas::class.java, canvas)

        assertEquals(emptyList<RectF>(), clearRects)
        assertEquals(listOf("render"), events)
    }

    @Test
    fun drawClearsOnlyOverscrolledCacheOnlyMargin() {
        val events = mutableListOf<String>()
        val clearRects = mutableListOf<RectF>()
        val view = testHistoryCanvasView(
            historyRenderer = FakeHistoryRenderer {
                events += "render"
            }
        )
        view.canvasDimensions = Size(4, 4)
        view.viewportRect = RectF(0f, -1f, 4f, 3f)
        view.setViewportTransform(CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 1f))
        view.setInteracting(true)
        view.layout(0, 0, 4, 4)

        val canvas = RecordingCanvas(
            bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888),
            events = events,
            clearRects = clearRects,
        )

        invokePrivate(view, "onDraw", Canvas::class.java, canvas)

        assertEquals(listOf(RectF(0f, 0f, 4f, 1f)), clearRects)
        assertEquals(listOf("clear", "render"), events)
    }

    @Test
    fun drawClearsCacheOnlyMarginsOutsideVisiblePageRect() {
        val events = mutableListOf<String>()
        val clearRects = mutableListOf<RectF>()
        val view = testHistoryCanvasView(
            historyRenderer = FakeHistoryRenderer {
                events += "render"
            }
        )
        view.pageLayout = PageLayout.build(
            pageContents = listOf(
                PageContentData(
                    pageIndex = 0,
                    type = PageContentType.PDF,
                    sourcePageWidth = 4f,
                    sourcePageHeight = 4f,
                ),
                PageContentData(
                    pageIndex = 1,
                    type = PageContentType.PDF,
                    sourcePageWidth = 2f,
                    sourcePageHeight = 4f,
                ),
            ),
            defaultPageWidthPx = 4f,
            defaultPageHeightPx = 4f,
            pageGapPx = 1f,
        )
        view.canvasDimensions = Size(4, 9)
        view.viewportRect = RectF(0f, 5f, 4f, 9f)
        view.setViewportTransform(CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = -5f))
        view.setInteracting(true)
        view.layout(0, 0, 4, 4)

        val canvas = RecordingCanvas(
            bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888),
            events = events,
            clearRects = clearRects,
        )

        invokePrivate(view, "onDraw", Canvas::class.java, canvas)

        assertEquals(
            listOf(
                RectF(0f, 0f, 1f, 4f),
                RectF(3f, 0f, 4f, 4f),
            ),
            clearRects,
        )
        assertEquals(listOf("clear", "clear", "render"), events)
    }

    @Test
    fun drawClearsFullViewBoundsWhenDocumentFillsView() {
        val events = mutableListOf<String>()
        val clearRects = mutableListOf<RectF>()
        val view = testHistoryCanvasView(
            historyRenderer = FakeHistoryRenderer {
                events += "render"
            }
        )
        view.canvasDimensions = Size(4, 4)
        view.layout(0, 0, 4, 4)

        val canvas = RecordingCanvas(
            bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888),
            events = events,
            clearRects = clearRects,
        )

        invokePrivate(view, "onDraw", Canvas::class.java, canvas)

        assertEquals(listOf(RectF(0f, 0f, 4f, 4f)), clearRects)
        assertEquals(listOf("clear", "render"), events)
    }

    @Test
    fun applyRenderInputsReportsChangesWithoutInvalidating() {
        val view = testHistoryCanvasView()
        val shadow = shadowOf(view)
        val drawingData = DrawingData()
        val inputs = renderInputs(drawingData)

        shadow.clearWasInvalidated()
        assertTrue(view.applyRenderInputs(inputs))
        assertFalse(shadow.wasInvalidated())
        val initialGeneration = view.snapshotRenderState()!!.viewportGeneration

        assertFalse(view.applyRenderInputs(inputs.copy(viewportRect = RectF(0f, 0f, 100f, 100f))))
        assertFalse(shadow.wasInvalidated())

        assertTrue(view.applyRenderInputs(inputs.copy(viewportRect = RectF(0f, 10f, 100f, 110f))))
        assertFalse(shadow.wasInvalidated())
        assertTrue(view.snapshotRenderState()!!.viewportGeneration > initialGeneration)
    }

    @Test
    fun applyRenderInputsClearsHistoryCacheWhenActiveBranchChanges() {
        val renderer = FakeHistoryRenderer()
        val view = testHistoryCanvasView(historyRenderer = renderer)
        val inputs = renderInputs(DrawingData())

        view.applyRenderInputs(inputs)

        assertTrue(view.applyRenderInputs(inputs.copy(activeBranchId = "empty-branch")))
        assertEquals(1, renderer.clearCacheCount)
        assertFalse(view.applyRenderInputs(inputs.copy(activeBranchId = "empty-branch")))
        assertEquals(1, renderer.clearCacheCount)
    }

    @Test
    fun externalInvalidationDisabledSuppressesLegacySetterInvalidation() {
        val view = testHistoryCanvasView()
        val shadow = shadowOf(view)
        view.externalInvalidationDisabled = true

        shadow.clearWasInvalidated()
        view.canvasConfig = CanvasConfig(format = CanvasFormat.A4)

        assertFalse(shadow.wasInvalidated())
    }

    @Test
    fun emptyDrawingHistoryPrefetchCompletesWithoutInvalidation() {
        val renderer = RecordingPrefetchHistoryRenderer()
        val view = testHistoryCanvasView(renderer)
        view.applyRenderInputs(renderInputs(DrawingData()))
        setPrivateLong(view, "lastViewportTransformUpdateUptimeMs", -1_000L)
        val shadow = shadowOf(view)
        shadow.clearWasInvalidated()

        view.prefetchHistoryCache(listOf(1f))

        assertTrue(renderer.prefetchStates.isEmpty())
        assertFalse(getPrivateBoolean(view, "pendingIdleHistoryPrefetch"))
        assertFalse(shadow.wasInvalidated())
    }

    @Test
    fun snapshotInvalidateWithinThrottleWindowIsCoalesced() {
        val view = testHistoryCanvasView()
        setPrivateLong(view, "lastViewportTransformUpdateUptimeMs", -1_000L)

        invokePrivate(view, "scheduleSnapshotInvalidate")
        val firstInvalidateAt = getPrivateLong(view, "lastSnapshotInvalidateUptimeMs")
        assertTrue(firstInvalidateAt > 0L)

        invokePrivate(view, "scheduleSnapshotInvalidate")
        assertTrue(getPrivateBoolean(view, "pendingSnapshotInvalidate"))
    }

    @Test
    fun multipleVisiblePdfCacheEventsAreCoalescedIntoOneBatch() {
        val view = pdfConfiguredHistoryCanvasView()
        setPrivateLong(view, "lastViewportTransformUpdateUptimeMs", -1_000L)
        setPrivateLong(view, "lastSnapshotInvalidateUptimeMs", SystemClock.uptimeMillis())

        val event = pdfSnapshotEvent(PdfRenderRequestClass.VISIBLE_FOREGROUND)
        invokePrivate(view, "handlePdfSnapshotCached", PdfSnapshotCachedEvent::class.java, event)
        invokePrivate(view, "handlePdfSnapshotCached", PdfSnapshotCachedEvent::class.java, event.copy(generation = 2L))

        assertTrue(getPrivateBoolean(view, "pendingPdfSnapshotBatch"))
        assertTrue(getPrivateBoolean(view, "pendingPdfSnapshotPlan"))
        assertTrue(getPrivateBoolean(view, "pendingPdfSnapshotInvalidate"))
        assertFalse(getPrivateBoolean(view, "pendingPdfViewportSchedule"))

        runPrivateRunnable(view, "pdfSnapshotBatchRunnable")

        assertFalse(getPrivateBoolean(view, "pendingPdfSnapshotBatch"))
        assertFalse(getPrivateBoolean(view, "pendingPdfSnapshotPlan"))
        assertFalse(getPrivateBoolean(view, "pendingPdfSnapshotInvalidate"))
        assertTrue(getPrivateBoolean(view, "pendingPdfViewportSchedule"))
        assertTrue(getPrivateBoolean(view, "pendingSnapshotInvalidate"))

        view.setRenderingActive(false)
    }

    @Test
    fun speculativePdfCacheEventDoesNotSchedulePlanOrInvalidate() {
        val view = pdfConfiguredHistoryCanvasView()

        invokePrivate(
            view,
            "handlePdfSnapshotCached",
            PdfSnapshotCachedEvent::class.java,
            pdfSnapshotEvent(PdfRenderRequestClass.IDLE_GUARD_BAND),
        )
        invokePrivate(
            view,
            "handlePdfSnapshotCached",
            PdfSnapshotCachedEvent::class.java,
            pdfSnapshotEvent(PdfRenderRequestClass.NEARBY_PREFETCH),
        )

        assertFalse(getPrivateBoolean(view, "pendingPdfSnapshotBatch"))
        assertFalse(getPrivateBoolean(view, "pendingPdfSnapshotPlan"))
        assertFalse(getPrivateBoolean(view, "pendingPdfSnapshotInvalidate"))
        assertFalse(getPrivateBoolean(view, "pendingPdfViewportSchedule"))
        assertFalse(getPrivateBoolean(view, "pendingSnapshotInvalidate"))

        view.setRenderingActive(false)
    }

    @Test
    fun pdfSnapshotBatchIsCancelledWhenRenderingBecomesInactive() {
        val view = pdfConfiguredHistoryCanvasView()

        invokePrivate(
            view,
            "handlePdfSnapshotCached",
            PdfSnapshotCachedEvent::class.java,
            pdfSnapshotEvent(PdfRenderRequestClass.VISIBLE_FOREGROUND),
        )
        assertTrue(getPrivateBoolean(view, "pendingPdfSnapshotBatch"))

        view.setRenderingActive(false)

        assertFalse(getPrivateBoolean(view, "pdfCallbacksAccepted"))
        assertFalse(getPrivateBoolean(view, "pendingPdfSnapshotBatch"))
        assertFalse(getPrivateBoolean(view, "pendingPdfSnapshotPlan"))
        assertFalse(getPrivateBoolean(view, "pendingPdfSnapshotInvalidate"))
    }

    @Test
    fun sourceValidationUsesSamePdfUiBatch() {
        val view = pdfConfiguredHistoryCanvasView()

        invokePrivate(
            view,
            "handlePdfSourceValidationChanged",
            PdfPageIdentity::class.java,
            PdfPageIdentity(
                noteId = 1L,
                sourcePath = "doc.pdf",
                pageIndex = 0,
            ),
        )

        assertTrue(getPrivateBoolean(view, "pendingPdfSnapshotBatch"))
        assertTrue(getPrivateBoolean(view, "pendingPdfSnapshotPlan"))
        assertTrue(getPrivateBoolean(view, "pendingPdfSnapshotInvalidate"))
        assertFalse(getPrivateBoolean(view, "pendingPdfViewportSchedule"))

        view.setRenderingActive(false)
    }

    @Test
    fun visiblePdfCacheEventStillUsesSnapshotInvalidateThrottle() {
        val view = pdfConfiguredHistoryCanvasView()
        setPrivateLong(view, "lastViewportTransformUpdateUptimeMs", -1_000L)
        setPrivateLong(view, "lastSnapshotInvalidateUptimeMs", SystemClock.uptimeMillis())

        invokePrivate(
            view,
            "handlePdfSnapshotCached",
            PdfSnapshotCachedEvent::class.java,
            pdfSnapshotEvent(PdfRenderRequestClass.VISIBLE_FALLBACK),
        )
        runPrivateRunnable(view, "pdfSnapshotBatchRunnable")

        assertTrue(getPrivateBoolean(view, "pendingSnapshotInvalidate"))

        view.setRenderingActive(false)
    }

    @Test
    fun snapshotRenderStateAllowsAllVisiblePagesWhenStable() {
        val view = testHistoryCanvasView()
        val layout = PageLayout.build(
            pageContents = pdfPageContents(5),
            defaultPageWidthPx = 100f,
            defaultPageHeightPx = 100f,
            pageGapPx = 10f,
            minimumPageCount = 5,
        )

        view.initData(DrawingData())
        view.pageLayout = layout
        view.viewportRect = RectF(0f, 95f, 100f, 225f)
        setPrivateLong(view, "lastViewportTransformUpdateUptimeMs", -1_000L)

        assertEquals(listOf(1, 0, 2), view.snapshotRenderState()?.pdfHighQualityAllowedPages)
    }

    @Test
    fun snapshotRenderStateKeepsFinalDemandForAllVisiblePagesWhileInteracting() {
        val view = testHistoryCanvasView()
        val layout = PageLayout.build(
            pageContents = pdfPageContents(3),
            defaultPageWidthPx = 100f,
            defaultPageHeightPx = 100f,
            pageGapPx = 10f,
            minimumPageCount = 3,
        )

        view.initData(DrawingData())
        view.pageLayout = layout
        view.viewportRect = RectF(0f, 0f, 100f, 220f)
        view.setInteracting(true)

        assertEquals(listOf(1, 0), view.snapshotRenderState()?.pdfHighQualityAllowedPages)
    }

    @Test
    fun snapshotRenderStateKeepsFinalDemandForAllVisiblePagesWhenScaleUnsettled() {
        val view = testHistoryCanvasView()
        val layout = PageLayout.build(
            pageContents = pdfPageContents(3),
            defaultPageWidthPx = 100f,
            defaultPageHeightPx = 100f,
            pageGapPx = 10f,
            minimumPageCount = 3,
        )

        view.initData(DrawingData())
        view.pageLayout = layout
        view.viewportRect = RectF(0f, 0f, 100f, 220f)
        view.setViewportTransform(CanvasViewportTransform(scale = 2f, offsetX = 0f, offsetY = 0f))
        setPrivateLong(view, "lastViewportTransformUpdateUptimeMs", -1_000L)

        assertEquals(listOf(1, 0), view.snapshotRenderState()?.pdfHighQualityAllowedPages)
    }


    @Test
    fun snapshotRenderStateKeepsSettledHistoryBucketDuringZoomOut() {
        val view = testHistoryCanvasView()
        view.initData(DrawingData())
        view.canvasDimensions = Size(1000, 1000)
        view.viewportRect = RectF(0f, 0f, 1000f, 1000f)
        setPrivateLong(view, "lastViewportTransformUpdateUptimeMs", -1_000L)

        view.setRenderScaleBucket(10f)
        view.setViewportTransform(CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f))
        view.setInteracting(true)

        val state = view.snapshotRenderState()!!

        assertEquals(10f, state.renderScaleBucket ?: 0f, 0.0001f)
        assertEquals(10f, state.historyRenderScaleBucket ?: 0f, 0.0001f)
        assertEquals(10f, state.stableRenderScale, 0.0001f)
    }

    @Test
    fun schedulePdfHighQualityCatchUpStableTriggersSnapshotInvalidate() {
        val view = testHistoryCanvasView()
        setPrivateLong(view, "lastViewportTransformUpdateUptimeMs", -1_000L)

        invokePrivate(view, "schedulePdfHighQualityCatchUp")

        assertTrue(getPrivateLong(view, "lastSnapshotInvalidateUptimeMs") > 0L)
    }

    @Test
    fun schedulePdfHighQualityCatchUpDuringRealtimeDefersWork() {
        val view = testHistoryCanvasView()
        view.markRealtimeInputActive()

        invokePrivate(view, "schedulePdfHighQualityCatchUp")

        assertTrue(getPrivateBoolean(view, "pendingDeferredHistoryCatchUp"))
    }

    @Test
    fun standalonePdfViewportFallbackRemainsAvailableWithoutSharedMotion() {
        val view = pdfConfiguredHistoryCanvasView()
        view.setInteracting(true)
        view.setInteracting(false)

        assertTrue(getPrivateBoolean(view, "pendingPdfViewportSchedule"))
    }

    @Test
    fun coordinatorOwnedPdfSettleRequestsPublicViewportWakeup() {
        val view = pdfConfiguredHistoryCanvasView()
        var triggerCount = 0
        view.requireCanvasRenderMotion()
        view.onCoordinatedPdfViewportTrigger = { triggerCount++ }

        view.setInteracting(true)
        view.setInteracting(false)
        runPrivateRunnable(view, "settleInvalidateRunnable")

        assertEquals(1, triggerCount)
        assertFalse(getPrivateBoolean(view, "pendingPdfViewportSchedule"))
    }

    @Test
    fun realtimeInputUsesCoordinatorTriggerWhenAvailable() {
        val view = pdfConfiguredHistoryCanvasView()
        var triggerCount = 0
        view.onRealtimeInputActivity = { triggerCount++ }

        view.markRealtimeInputActive()

        assertEquals(1, triggerCount)
        assertFalse(getPrivateBoolean(view, "pendingPdfViewportSchedule"))
    }

    @Test
    fun pdfFailureCooldownSchedulesOneDelayedRetryWithoutImmediateInvalidate() {
        val view = testHistoryCanvasView()
        setPrivateLong(view, "lastViewportTransformUpdateUptimeMs", -1_000L)
        val shadow = shadowOf(view)
        shadow.clearWasInvalidated()

        invokePrivate(view, "schedulePdfHighQualityCatchUp", java.lang.Long.TYPE, 1_000L)

        assertTrue(getPrivateBoolean(view, "pendingPdfRetry"))
        assertFalse(shadow.wasInvalidated())
    }

    @Test
    fun fastScrollSettlesWithoutAnotherViewportSampleAndRequestsCatchUp() {
        val view = testHistoryCanvasView()
        view.initData(DrawingData())
        view.canvasDimensions = Size(100, 10_000)
        view.viewportRect = RectF(0f, 0f, 100f, 100f)
        view.viewportRect = RectF(0f, 10_000f, 100f, 10_100f)

        assertTrue(view.snapshotRenderState()?.isFastScrolling == true)

        setPrivateLong(view, "lastViewportRectSampleUptimeMs", SystemClock.uptimeMillis() - 200L)
        runPrivateRunnable(view, "fastScrollSettleRunnable")

        assertFalse(view.snapshotRenderState()?.isFastScrolling == true)
        assertFalse(getPrivateBoolean(view, "pendingFastScrollSettle"))
        assertTrue(getPrivateBoolean(view, "pendingSettleInvalidate"))
    }

    @Test
    fun stableRenderScaleApplyRunnableReschedulesWhileHoldRemainsActive() {
        val view = testHistoryCanvasView()

        view.setInteracting(true)
        view.setRenderScaleBucket(2f)

        assertTrue(getPrivateBoolean(view, "pendingStableRenderScaleApply"))
        runPrivateRunnable(view, "stableRenderScaleApplyRunnable")

        assertTrue(getPrivateBoolean(view, "pendingStableRenderScaleApply"))
    }

    @Test
    fun stableRenderScaleApplyRunnableAppliesScaleAndSchedulesCatchUpWhenStable() {
        val view = testHistoryCanvasView()

        view.setInteracting(true)
        view.setRenderScaleBucket(2f)
        view.setInteracting(false)
        setPrivateLong(view, "lastViewportTransformUpdateUptimeMs", -1_000L)

        runPrivateRunnable(view, "stableRenderScaleApplyRunnable")

        assertEquals(2f, getPrivateFloat(view, "renderScaleBucket"), 0.0001f)
        assertFalse(getPrivateBoolean(view, "pendingStableRenderScaleApply"))
    }

    @Test
    fun viewportPresentationUsesPreciseDocumentOriginsForSmallLatePageDelta() {
        val view = testHistoryCanvasView()
        val base = CanvasViewportTransform(
            scale = 4f,
            offsetX = 0f,
            offsetY = -400_000_000f,
            screenOriginDocumentX = 0.0,
            screenOriginDocumentY = 100_000_000.0,
        )
        val current = CanvasViewportTransform(
            scale = 4f,
            offsetX = 0f,
            offsetY = -400_000_000f,
            screenOriginDocumentX = 0.0,
            screenOriginDocumentY = 100_000_000.125,
        )

        view.setViewportTransform(base)
        view.setViewportTransformPresentation(current)

        assertEquals(-0.5f, view.translationY, 0.0001f)
    }

    @Test
    fun viewportPresentationKeepsAppliedRenderInputsUntilItIsCleared() {
        val view = testHistoryCanvasView()
        val applied = renderInputs(DrawingData()).copy(
            viewportTransform = CanvasViewportTransform(scale = 2f, offsetX = -10f, offsetY = -20f),
        )
        view.applyRenderInputs(applied)

        view.setViewportTransformPresentation(
            CanvasViewportTransform(scale = 4f, offsetX = -40f, offsetY = -80f),
        )

        assertTrue(view.isViewportTransformPresentationActive())
        assertEquals(applied.viewportTransform, view.snapshotRenderState()!!.viewportTransform)
        assertEquals(2f, view.scaleX, 0.0001f)

        view.setViewportTransformPresentation(null)

        assertFalse(view.isViewportTransformPresentationActive())
        assertEquals(1f, view.scaleX, 0.0001f)
    }

    @Test
    fun cacheOnlyPanUsesLiveViewportAndBoundedMediumRenderScale() {
        val view = testHistoryCanvasView()
        val settledTransform = CanvasViewportTransform(scale = 2f, offsetX = 0f, offsetY = 0f)
        val liveTransform = CanvasViewportTransform(scale = 2f, offsetX = -120f, offsetY = -60f)
        view.applyRenderInputs(
            renderInputs(DrawingData()).copy(
                viewportTransform = settledTransform,
                renderScaleBucket = settledTransform.safeScale,
            )
        )
        setPrivateLong(view, "lastViewportTransformUpdateUptimeMs", -1_000L)
        runPrivateRunnable(view, "stableRenderScaleApplyRunnable")
        view.setInteracting(true)

        view.applyRenderInputs(
            renderInputs(DrawingData()).copy(
                allowInteractiveTileMissRenders = true,
                cacheOnlyComposition = true,
                viewportInteraction = HistoryViewportInteraction.Pan,
                viewportTransform = liveTransform,
                viewportRect = RectF(40f, 20f, 140f, 120f),
                renderScaleBucket = settledTransform.safeScale,
            )
        )
        setPrivateField(view, "isFastScrolling", false)

        val state = view.snapshotRenderState()!!
        assertEquals(liveTransform, state.viewportTransform)
        assertEquals(settledTransform.safeScale, state.renderScaleBucket ?: 0f, 0.0001f)
        assertEquals(settledTransform.safeScale * 0.85f, state.historyRenderScaleBucket ?: 0f, 0.0001f)
        assertEquals(HistoryViewportInteraction.Pan, state.viewportInteraction)
        assertTrue(state.cacheOnlyComposition)
        assertFalse(state.shouldSuppressNewHistoryTileRenders())
    }

    @Test
    fun directZoomObservationSuppressesRasterBeforeRenderInputsRecompose() {
        val view = testHistoryCanvasView()
        view.applyRenderInputs(
            renderInputs(DrawingData()).copy(
                allowInteractiveTileMissRenders = true,
                cacheOnlyComposition = true,
                viewportInteraction = HistoryViewportInteraction.Pan,
            )
        )
        view.setInteracting(true)

        view.setViewportInteraction(HistoryViewportInteraction.Zoom)

        val state = view.snapshotRenderState()!!
        assertEquals(HistoryViewportInteraction.Zoom, state.viewportInteraction)
        assertTrue(state.shouldSuppressNewHistoryTileRenders())
    }

    @Test
    fun onDrawKeepsLiveZoomOnSettledBucketAndSuppressesRasterization() {
        val renderer = StateRecordingHistoryRenderer()
        val view = testHistoryCanvasView(renderer)
        val settledTransform = CanvasViewportTransform(scale = 10f, offsetX = 0f, offsetY = 0f)
        val liveZoomOutTransform = CanvasViewportTransform(scale = 9f, offsetX = -20f, offsetY = -10f)
        view.layout(0, 0, 200, 100)
        view.applyRenderInputs(
            renderInputs(DrawingData()).copy(
                viewportTransform = settledTransform,
                renderScaleBucket = settledTransform.safeScale,
                viewportRect = RectF(0f, 0f, 20f, 10f),
            )
        )
        setPrivateLong(view, "lastViewportTransformUpdateUptimeMs", -1_000L)
        runPrivateRunnable(view, "stableRenderScaleApplyRunnable")
        view.setInteracting(true)
        view.applyRenderInputs(
            renderInputs(DrawingData()).copy(
                allowInteractiveTileMissRenders = true,
                cacheOnlyComposition = true,
                viewportInteraction = HistoryViewportInteraction.Zoom,
                viewportTransform = liveZoomOutTransform,
                renderScaleBucket = settledTransform.safeScale,
                viewportRect = RectF(2f, 1f, 24f, 12f),
            )
        )

        invokePrivate(
            view,
            "onDraw",
            Canvas::class.java,
            Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)),
        )

        val state = renderer.states.single()
        assertEquals(liveZoomOutTransform, state.viewportTransform)
        assertEquals(settledTransform.safeScale, state.historyRenderScaleBucket ?: 0f, 0.0001f)
        assertEquals(HistoryViewportInteraction.Zoom, state.viewportInteraction)
        assertTrue(state.cacheOnlyComposition)
        assertTrue(state.shouldSuppressNewHistoryTileRenders())
    }

    @Test
    fun immediateViewportCatchUpBypassesPanSettleWindow() {
        val view = testHistoryCanvasView()
        view.applyRenderInputs(renderInputs(DrawingData()))

        view.setInteracting(true)
        view.setInteracting(false)

        assertTrue(view.snapshotRenderState()!!.isInteracting)

        view.requestImmediateViewportCatchUp()

        assertFalse(view.snapshotRenderState()!!.isInteracting)
    }

    @Test
    fun transformEndKeepsImmediateCatchUpUntilExactPresentationReportsComplete() {
        val renderer = SettleHandoffHistoryRenderer()
        val view = testHistoryCanvasView(renderer)
        val transform = CanvasViewportTransform(scale = 2f, offsetX = 0f, offsetY = 0f)
        view.layout(0, 0, 100, 100)
        view.applyRenderInputs(
            renderInputs(DrawingData()).copy(
                allowInteractiveTileMissRenders = true,
                cacheOnlyComposition = true,
                viewportTransform = transform,
                renderScaleBucket = 2f,
                viewportRect = RectF(0f, 0f, 50f, 50f),
            ),
        )
        setPrivateLong(view, "lastViewportTransformUpdateUptimeMs", -1_000L)
        runPrivateRunnable(view, "stableRenderScaleApplyRunnable")
        view.setInteracting(true)
        view.applyRenderInputs(
            renderInputs(DrawingData()).copy(
                allowInteractiveTileMissRenders = true,
                cacheOnlyComposition = true,
                viewportTransform = CanvasViewportTransform(scale = 2f, offsetX = -10f, offsetY = 0f),
                renderScaleBucket = 2f,
                viewportRect = RectF(5f, 0f, 55f, 50f),
            ),
        )
        invokePrivate(view, "onDraw", Canvas::class.java, Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)))

        setPrivateLong(view, "lastViewportTransformUpdateUptimeMs", -1_000L)
        view.setInteracting(false)
        view.requestImmediateViewportCatchUp()
        invokePrivate(view, "onDraw", Canvas::class.java, Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)))
        invokePrivate(view, "onDraw", Canvas::class.java, Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)))

        val interactive = renderer.states.first()
        val partialExact = renderer.states[1]
        val exactComplete = renderer.states[2]
        assertEquals(HistoryViewportInteraction.Pan, interactive.viewportInteraction)
        assertEquals(1.7f, interactive.historyRenderScaleBucket ?: 0f, 0.0001f)
        assertEquals(HistoryViewportInteraction.Settled, partialExact.viewportInteraction)
        assertTrue(partialExact.immediateViewportCatchUp)
        assertEquals(2f, partialExact.historyRenderScaleBucket ?: 0f, 0.0001f)
        assertTrue(exactComplete.immediateViewportCatchUp)
        assertEquals(listOf(1, 0), renderer.diagnostics.map { it.visibleExactMissTileCount })
        assertTrue(renderer.diagnostics.all { it.visibleTransparentForCorrectnessTileCount == 0 })
        assertEquals(listOf(1L, 2L), renderer.diagnostics.map { it.presentationGeneration })

        invokePrivate(view, "onDraw", Canvas::class.java, Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)))
        assertFalse(renderer.states.last().immediateViewportCatchUp)
    }

    @Test
    fun interactiveTileRenderingUsesMediumScaleUntilViewportSettles() {
        val view = testHistoryCanvasView()
        view.applyRenderInputs(
            renderInputs(DrawingData()).copy(
                allowInteractiveTileMissRenders = true,
            )
        )

        view.setInteracting(true)

        assertEquals(0.85f, view.snapshotRenderState()!!.historyRenderScaleBucket!!, 0.0001f)
    }

    @Test
    fun fastInteractiveTileRenderingKeepsMinimumQualityScale() {
        val view = testHistoryCanvasView()
        view.applyRenderInputs(
            renderInputs(DrawingData()).copy(
                allowInteractiveTileMissRenders = true,
            )
        )
        view.setInteracting(true)
        setPrivateField(view, "isFastScrolling", true)

        assertEquals(0.85f, view.snapshotRenderState()!!.historyRenderScaleBucket!!, 0.0001f)
    }

    @Test
    fun settledHistoryRenderingKeepsExactScaleTarget() {
        val view = testHistoryCanvasView()
        view.applyRenderInputs(
            renderInputs(DrawingData()).copy(
                viewportTransform = CanvasViewportTransform(scale = 2f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 2f,
            )
        )
        setPrivateField(view, "renderScaleBucket", 2f)
        setPrivateLong(view, "lastViewportTransformUpdateUptimeMs", -1_000L)

        assertEquals(2f, view.snapshotRenderState()!!.historyRenderScaleBucket!!, 0.0001f)
    }

    @Test
    fun prefetchHistoryCacheRunsRequestedScaleBatches() {
        val historyRenderer = RecordingPrefetchHistoryRenderer()
        val view = testHistoryCanvasView(historyRenderer = historyRenderer)

        view.prefetchHistoryCache(
            state = InkHistoryRenderState(
                drawingData = null,
                hiddenStrokeIds = emptySet(),
                allowInteractiveTileMissRenders = false,
                canvasConfig = CanvasConfig(),
                canvasDimensions = Size(400, 100),
                pageLayout = null,
                pageGapPx = 0f,
                viewportTransform = CanvasViewportTransform(scale = 8f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 8f,
                historyRenderScaleBucket = 8f,
                viewportRect = RectF(0f, 0f, 100f, 100f),
                contentRevision = 0L,
                pageBackgroundRenderer = com.lavacrafter.notes.ink.PageBackgroundRenderer(RuntimeEnvironment.getApplication()),
            ),
            renderScaleBuckets = listOf(8f),
        )

        runPrivateRunnable(view, "idleHistoryPrefetchRunnable")

        assertEquals(listOf(8f), historyRenderer.prefetchStates.mapNotNull { it.historyRenderScaleBucket })
        assertEquals(listOf(8f), historyRenderer.prefetchStates.mapNotNull { it.renderScaleBucket })
    }

    @Test
    fun prefetchHistoryCacheCancelsWhenViewportGenerationChanges() {
        val historyRenderer = RecordingPrefetchHistoryRenderer()
        val view = testHistoryCanvasView(historyRenderer = historyRenderer)
        val inputs = renderInputs(DrawingData())
        view.applyRenderInputs(inputs)
        val requestedState = view.snapshotRenderState()!!.copy(drawingData = null)

        view.prefetchHistoryCache(requestedState, listOf(1f))
        view.applyRenderInputs(inputs.copy(viewportRect = RectF(0f, 10f, 100f, 110f)))
        runPrivateRunnable(view, "idleHistoryPrefetchRunnable")

        assertTrue(historyRenderer.prefetchStates.isEmpty())
    }

    @Test
    fun interactionStartSuspendsIdlePrefetchWithoutCancellingRendererSession() {
        val historyRenderer = RecordingPrefetchHistoryRenderer()
        val view = testHistoryCanvasView(historyRenderer = historyRenderer)
        val state = renderInputs(DrawingData()).let {
            view.applyRenderInputs(it)
            view.snapshotRenderState()!!.copy(drawingData = null)
        }
        view.prefetchHistoryCache(state, listOf(1f))

        view.setInteracting(true)
        runPrivateRunnable(view, "idleHistoryPrefetchRunnable")

        assertTrue(historyRenderer.cancelReasons.none { it == "interacting" })
        assertTrue(historyRenderer.prefetchStates.isEmpty())
    }

    @Test
    fun viewportMotionSnapshotCarriesTwoDimensionalVelocity() {
        val view = testHistoryCanvasView()
        view.applyRenderInputs(renderInputs(DrawingData()))
        setPrivateField(view, "smoothedViewportVelocityX", 120f)
        setPrivateField(view, "smoothedViewportVelocityY", -80f)
        setPrivateLong(view, "lastViewportMotionSampleUptimeMs", SystemClock.uptimeMillis().coerceAtLeast(1L))

        val motion = view.snapshotRenderState()!!.viewportMotion

        assertEquals(120f, motion.velocityX, 0.0001f)
        assertEquals(-80f, motion.velocityY, 0.0001f)
        assertTrue(motion.isReliable)
    }

    @Test
    fun settledRenderStateRetainsLastHistoryPrefetchInteractionHint() {
        val view = testHistoryCanvasView()
        view.applyRenderInputs(renderInputs(DrawingData()))

        view.setViewportInteraction(HistoryViewportInteraction.Zoom)
        view.setViewportInteraction(HistoryViewportInteraction.Settled)

        assertEquals(
            HistoryPrefetchInteractionHint.PostZoom,
            view.snapshotRenderState()!!.prefetchInteractionHint,
        )
    }

    @Test
    fun settledPrefetchKeepsFinalReliableDirectionAfterRawSampleExpires() {
        val historyRenderer = RecordingPrefetchHistoryRenderer()
        val view = testHistoryCanvasView(historyRenderer = historyRenderer)
        val drawingData = DrawingData().apply {
            strokes += testStroke(id = 41, bounds = RectF(0f, 0f, 10f, 10f))
        }
        view.applyRenderInputs(renderInputs(drawingData))
        setPrivateField(view, "smoothedViewportVelocityX", 240f)
        setPrivateField(view, "smoothedViewportVelocityY", -60f)
        setPrivateLong(view, "lastViewportMotionSampleUptimeMs", SystemClock.uptimeMillis().coerceAtLeast(1L))
        view.setInteracting(true)
        view.setInteracting(false)
        val expired = SystemClock.uptimeMillis() - 1_000L
        setPrivateLong(view, "lastViewportMotionSampleUptimeMs", expired)
        setPrivateLong(view, "lastViewportTransformUpdateUptimeMs", expired)
        setPrivateLong(view, "lastViewportSettledUptimeMs", expired)
        val state = view.snapshotRenderState()!!

        view.prefetchHistoryCache(state, listOf(1f))
        runPrivateRunnable(view, "idleHistoryPrefetchRunnable")

        val motion = historyRenderer.prefetchStates.single().viewportMotion
        assertEquals(240f, motion.velocityX, 0.0001f)
        assertEquals(-60f, motion.velocityY, 0.0001f)
        assertTrue(motion.isReliable)
        assertNotEquals(0, motion.directionBucket)

        historyRenderer.prefetchStates.clear()
        view.setViewportTransform(CanvasViewportTransform(scale = 1f, offsetX = -10f, offsetY = 0f))
        setPrivateLong(view, "lastViewportMotionSampleUptimeMs", expired)
        setPrivateLong(view, "lastViewportTransformUpdateUptimeMs", expired)
        setPrivateLong(view, "lastViewportSettledUptimeMs", expired)
        view.prefetchHistoryCache(view.snapshotRenderState()!!, listOf(1f))
        runPrivateRunnable(view, "idleHistoryPrefetchRunnable")

        assertFalse(historyRenderer.prefetchStates.single().viewportMotion.isReliable)
    }

    @Test
    fun stableAnchorSchedulesCoverageWithoutOnDrawExactGate() {
        val historyRenderer = RecordingPrefetchHistoryRenderer()
        val view = testHistoryCanvasView(historyRenderer = historyRenderer)
        val drawingData = DrawingData().apply {
            strokes += testStroke(id = 72, bounds = RectF(0f, 0f, 10f, 10f))
        }
        view.applyRenderInputs(renderInputs(drawingData))
        view.layout(0, 0, 100, 100)
        setPrivateLong(view, "lastViewportTransformUpdateUptimeMs", SystemClock.uptimeMillis() - 1_000L)
        val settledAt = SystemClock.uptimeMillis() - 1_000L
        setPrivateLong(view, "lastViewportTransformUpdateUptimeMs", settledAt)
        setPrivateLong(view, "lastViewportSettledUptimeMs", settledAt)

        val context = coordinatorRenderContext()
        view.applyCanvasRenderContext(context)
        view.requestHistoryCoveragePlanFromCoordinator(context, CanvasRenderEvent.ViewportChanged(context.sceneSnapshot))
        runPrivateRunnable(view, "idleHistoryPrefetchRunnable")

        assertEquals(1, historyRenderer.prefetchStates.size)
    }

    @Test
    fun visibleExactMissDoesNotPreventCoverageSessionCreation() {
        val historyRenderer = RecordingPrefetchHistoryRenderer()
        val view = testHistoryCanvasView(historyRenderer = historyRenderer)
        val drawingData = DrawingData().apply {
            strokes += testStroke(id = 73, bounds = RectF(0f, 0f, 10f, 10f))
        }
        view.applyRenderInputs(renderInputs(drawingData))
        view.layout(0, 0, 100, 100)
        markViewportSettled(view)
        val context = coordinatorRenderContext()
        view.applyCanvasRenderContext(context)

        view.requestHistoryCoveragePlanFromCoordinator(context, CanvasRenderEvent.ViewportChanged(context.sceneSnapshot))
        runPrivateRunnable(view, "idleHistoryPrefetchRunnable")

        assertEquals(1, historyRenderer.prefetchStates.size)
    }

    @Test
    fun minimumScaleChangeSchedulesExactlyOneReplacementPlan() {
        val historyRenderer = RecordingPrefetchHistoryRenderer()
        val view = testHistoryCanvasView(historyRenderer = historyRenderer)
        val drawingData = DrawingData().apply {
            strokes += testStroke(id = 74, bounds = RectF(0f, 0f, 10f, 10f))
        }
        view.applyRenderInputs(renderInputs(drawingData).copy(minimumReachableViewportScale = 0.5f))
        view.layout(0, 0, 100, 100)
        markViewportSettled(view)
        val context = coordinatorRenderContext()
        view.applyCanvasRenderContext(context)

        view.requestHistoryCoveragePlanFromCoordinator(context, CanvasRenderEvent.ViewportChanged(context.sceneSnapshot))
        runPrivateRunnable(view, "idleHistoryPrefetchRunnable")
        view.applyRenderInputs(renderInputs(drawingData).copy(minimumReachableViewportScale = 0.28f))
        view.requestHistoryCoveragePlanFromCoordinator(context, CanvasRenderEvent.ViewportChanged(context.sceneSnapshot))
        runPrivateRunnable(view, "idleHistoryPrefetchRunnable")

        assertEquals(2, historyRenderer.prefetchStates.size)
        assertEquals(0.28f, historyRenderer.prefetchStates.last().minimumReachableViewportScale, 0f)
    }

    @Test
    fun onDrawDoesNotCreateDuplicateCoverageSchedule() {
        val historyRenderer = RecordingPrefetchHistoryRenderer()
        val view = testHistoryCanvasView(historyRenderer = historyRenderer)
        val drawingData = DrawingData().apply {
            strokes += testStroke(id = 75, bounds = RectF(0f, 0f, 10f, 10f))
        }
        view.applyRenderInputs(renderInputs(drawingData))
        view.layout(0, 0, 100, 100)
        markViewportSettled(view)
        val context = coordinatorRenderContext()
        view.applyCanvasRenderContext(context)

        view.requestHistoryCoveragePlanFromCoordinator(context, CanvasRenderEvent.ViewportChanged(context.sceneSnapshot))
        runPrivateRunnable(view, "idleHistoryPrefetchRunnable")
        invokePrivate(
            view,
            "onDraw",
            Canvas::class.java,
            Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
        )
        runPrivateRunnable(view, "idleHistoryPrefetchRunnable")

        assertEquals(1, historyRenderer.prefetchStates.size)
    }

    @Test
    fun appendTileMutationIsCreatedForPureStrokeAddition() {
        val view = testHistoryCanvasView()
        setPrivateField(
            target = view,
            fieldName = "pendingHistoryInvalidationScope",
            value = HistoryInvalidationScope.strokeAdded(testStroke(id = 7, bounds = RectF(0f, 0f, 10f, 10f))),
        )
        setPrivateField(
            target = view,
            fieldName = "pendingHistoryInvalidationBaseContentRevision",
            value = 0L,
        )

        val mutation = invokePrivateWithResult<Any?>(view, "resolveHistoryTileAppendMutation", Long::class.javaPrimitiveType!!, 1L)

        assertTrue(mutation != null)
    }

    @Test
    fun appendTileMutationSurvivesDeferredRedrawsAndClearsAfterExactCoverage() {
        val historyRenderer = ExactMissHistoryRenderer()
        val view = testHistoryCanvasView(historyRenderer = historyRenderer)
        val drawingData = DrawingData().apply {
            strokes += testStroke(id = 8, bounds = RectF(0f, 0f, 10f, 10f))
        }
        view.applyRenderInputs(renderInputs(drawingData))
        view.layout(0, 0, 100, 100)
        setPrivateField(
            target = view,
            fieldName = "pendingHistoryInvalidationScope",
            value = HistoryInvalidationScope.strokeAdded(testStroke(id = 9, bounds = RectF(10f, 10f, 20f, 20f))),
        )
        setPrivateField(
            target = view,
            fieldName = "pendingHistoryInvalidationBaseContentRevision",
            value = drawingData.contentRevision - 1,
        )

        invokePrivate(
            view,
            "onDraw",
            Canvas::class.java,
            Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
        )
        invokePrivate(
            view,
            "onDraw",
            Canvas::class.java,
            Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
        )

        assertEquals(2, historyRenderer.states.size)
        assertTrue(historyRenderer.states.all { it.historyTileAppendMutation != null })

        historyRenderer.reportExactCoverage = true
        setPrivateLong(view, "lastViewportTransformUpdateUptimeMs", SystemClock.uptimeMillis() - 1_000L)
        invokePrivate(
            view,
            "onDraw",
            Canvas::class.java,
            Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
        )

        assertNull(
            invokePrivateWithResult<Any?>(view, "resolveHistoryTileAppendMutation", Long::class.javaPrimitiveType!!, drawingData.contentRevision),
        )
    }

    @Test
    fun snapshotRenderStateCarriesMinimumReachableViewportScale() {
        val view = testHistoryCanvasView()
        view.applyRenderInputs(renderInputs(DrawingData()).copy(minimumReachableViewportScale = 0.28f))

        assertEquals(0.28f, view.snapshotRenderState()!!.minimumReachableViewportScale)
    }

    @Test
    fun minimumReachableViewportScaleChangeIsApplied() {
        val view = testHistoryCanvasView()
        view.applyRenderInputs(renderInputs(DrawingData()).copy(minimumReachableViewportScale = 0.5f))

        assertTrue(view.applyRenderInputs(renderInputs(DrawingData()).copy(minimumReachableViewportScale = 0.28f)))
        assertEquals(0.28f, view.snapshotRenderState()!!.minimumReachableViewportScale)
    }

    @Test
    fun invalidMinimumReachableViewportScaleFallsBackToViewportScale() {
        val view = testHistoryCanvasView()
        view.applyRenderInputs(
            renderInputs(DrawingData()).copy(
                viewportTransform = CanvasViewportTransform(scale = 2f, offsetX = 0f, offsetY = 0f),
                minimumReachableViewportScale = Float.NaN,
            ),
        )

        assertEquals(2f, view.snapshotRenderState()!!.minimumReachableViewportScale)
    }

    @Test
    fun sameSettledInputsDoNotAdvanceAnchorGeneration() {
        val view = testHistoryCanvasView()
        view.applyRenderInputs(renderInputs(DrawingData()))
        markViewportSettled(view)

        val initialAnchorGeneration = view.snapshotRenderState()!!.historyCoverageAnchorGeneration
        val repeatedAnchorGeneration = view.snapshotRenderState()!!.historyCoverageAnchorGeneration

        assertEquals(initialAnchorGeneration, repeatedAnchorGeneration)
    }

    @Test
    fun liveZoomViewportGenerationDoesNotAdvanceCoverageAnchorGeneration() {
        val view = testHistoryCanvasView()
        val drawingData = DrawingData()
        view.applyRenderInputs(renderInputs(drawingData))
        markViewportSettled(view)
        val initial = view.snapshotRenderState()!!

        view.setInteracting(true)
        view.applyRenderInputs(
            renderInputs(drawingData).copy(
                viewportInteraction = HistoryViewportInteraction.Zoom,
                viewportTransform = CanvasViewportTransform(scale = 0.5f, offsetX = 0f, offsetY = 0f),
                viewportRect = RectF(-50f, -50f, 150f, 150f),
            ),
        )
        val zoomState = view.snapshotRenderState()!!

        assertTrue(zoomState.viewportGeneration > initial.viewportGeneration)
        assertEquals(initial.historyCoverageAnchorGeneration, zoomState.historyCoverageAnchorGeneration)
        assertEquals(initial.historyCoverageAnchorViewportRect, zoomState.historyCoverageAnchorViewportRect)
        assertEquals(initial.historyCoverageAnchorScale, zoomState.historyCoverageAnchorScale, 0f)
    }

    @Test
    fun settledViewportChangeAdvancesCoverageAnchorGeneration() {
        val view = testHistoryCanvasView()
        val drawingData = DrawingData()
        view.applyRenderInputs(renderInputs(drawingData))
        markViewportSettled(view)
        val initialAnchorGeneration = view.snapshotRenderState()!!.historyCoverageAnchorGeneration

        view.applyRenderInputs(renderInputs(drawingData).copy(viewportRect = RectF(100f, 0f, 200f, 100f)))
        markViewportSettled(view)
        val changed = view.snapshotRenderState()!!

        assertEquals(initialAnchorGeneration + 1L, changed.historyCoverageAnchorGeneration)
        assertEquals(RectF(100f, 0f, 200f, 100f), changed.historyCoverageAnchorViewportRect)
    }

    @Test
    fun minimumReachableScaleChangeAdvancesCoverageAnchorGeneration() {
        val view = testHistoryCanvasView()
        val drawingData = DrawingData()
        view.applyRenderInputs(renderInputs(drawingData))
        markViewportSettled(view)
        val initialAnchorGeneration = view.snapshotRenderState()!!.historyCoverageAnchorGeneration

        view.applyRenderInputs(renderInputs(drawingData).copy(minimumReachableViewportScale = 0.5f))
        val changed = view.snapshotRenderState()!!

        assertEquals(initialAnchorGeneration + 1L, changed.historyCoverageAnchorGeneration)
    }

    @Test
    fun snapshotRenderStateCarriesFrozenCoverageAnchorDuringZoom() {
        val view = testHistoryCanvasView()
        val drawingData = DrawingData()
        view.applyRenderInputs(renderInputs(drawingData))
        markViewportSettled(view)
        val settled = view.snapshotRenderState()!!

        view.setInteracting(true)
        view.applyRenderInputs(
            renderInputs(drawingData).copy(
                viewportInteraction = HistoryViewportInteraction.Zoom,
                viewportTransform = CanvasViewportTransform(scale = 0.5f, offsetX = 0f, offsetY = 0f),
                viewportRect = RectF(-50f, -50f, 150f, 150f),
            ),
        )

        val zoom = view.snapshotRenderState()!!
        assertEquals(settled.historyCoverageAnchorGeneration, zoom.historyCoverageAnchorGeneration)
        assertEquals(settled.historyCoverageAnchorViewportRect, zoom.historyCoverageAnchorViewportRect)
        assertEquals(settled.historyCoverageAnchorScale, zoom.historyCoverageAnchorScale, 0f)
    }

    @Test
    fun pureAppendDoesNotChangeCoverageGeometryAnchor() {
        val view = testHistoryCanvasView()
        val drawingData = DrawingData()
        view.applyRenderInputs(renderInputs(drawingData))
        markViewportSettled(view)
        val initial = view.snapshotRenderState()!!

        drawingData.strokes += testStroke(id = 91, bounds = RectF(10f, 10f, 20f, 20f))
        view.applyRenderInputs(renderInputs(drawingData).copy(sceneGeneration = 2L))
        val appended = view.snapshotRenderState()!!

        assertTrue(appended.contentRevision > initial.contentRevision)
        assertEquals(initial.historyCoverageAnchorGeneration, appended.historyCoverageAnchorGeneration)
        assertEquals(initial.historyCoverageAnchorViewportRect, appended.historyCoverageAnchorViewportRect)
    }

    private fun renderInputs(drawingData: DrawingData): HistoryCanvasRenderInputs {
        return HistoryCanvasRenderInputs(
            drawingData = drawingData,
            activeBranchId = "main",
            allowInteractiveTileMissRenders = false,
            canvasConfig = CanvasConfig(),
            canvasDimensions = Size(100, 100),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
            renderScaleBucket = 1f,
            minimumReachableViewportScale = 1f,
            renderPageBackgrounds = true,
            viewportRect = RectF(0f, 0f, 100f, 100f),
            pageLayout = null,
            pageGapPx = 0f,
            noteId = 1L,
            pageContents = emptyList(),
            noteContentFileStore = null,
        )
    }

    private fun coordinatorRenderContext(): CanvasRenderContext {
        val scene = CanvasSceneCoordinator().snapshot(
            CanvasSceneInput(
                noteId = 1L,
                branchId = "main",
                drawingData = DrawingData(),
                layoutRevision = 0L,
                canvasConfig = CanvasConfig(),
                canvasDimensions = null,
                pageLayout = null,
                pageGapPx = 0f,
                pageContents = emptyList(),
                imageObjects = emptyList(),
                mathWidgets = emptyList(),
                noteContentFileStore = null,
                viewportTransform = CanvasViewportTransform(1f, 0f, 0f),
                viewportRect = RectF(0f, 0f, 100f, 100f),
                isInteracting = false,
            ),
        )
        val motion = CanvasViewportMotionSnapshot(
            state = CanvasViewportMotionState.Settled,
            stableViewportRect = RectF(0f, 0f, 100f, 100f),
            currentViewportRect = RectF(0f, 0f, 100f, 100f),
            stableScale = 1f,
            liveScale = 1f,
            screenfulDistance = 0f,
            documentVelocityX = 0f,
            documentVelocityY = 0f,
            anchorGeneration = 1L,
        )
        return CanvasRenderContext(scene, motion, motion.anchorGeneration, true, 1L)
    }

    private fun testHistoryCanvasView(historyRenderer: InkHistoryRenderer = FakeHistoryRenderer()): HistoryCanvasView {
        return HistoryCanvasView(
            context = RuntimeEnvironment.getApplication(),
            historyRenderer = historyRenderer,
        )
    }

    private fun markViewportSettled(view: HistoryCanvasView) {
        val settledAt = SystemClock.uptimeMillis() - 1_000L
        setPrivateLong(view, "lastViewportTransformUpdateUptimeMs", settledAt)
        setPrivateLong(view, "lastViewportSettledUptimeMs", settledAt)
    }

    private fun invokePrivate(target: Any, methodName: String) {
        target.javaClass.getDeclaredMethod(methodName).apply {
            isAccessible = true
            invoke(target)
        }
    }

    private fun invokePrivate(target: Any, methodName: String, parameterType: Class<*>, argument: Any?) {
        target.javaClass.getDeclaredMethod(methodName, parameterType).apply {
            isAccessible = true
            invoke(target, argument)
        }
    }

    private fun <T> invokePrivateWithResult(target: Any, methodName: String, parameterType: Class<*>, argument: Any): T {
        @Suppress("UNCHECKED_CAST")
        return target.javaClass.getDeclaredMethod(methodName, parameterType).apply {
            isAccessible = true
        }.invoke(target, argument) as T
    }

    private fun runPrivateRunnable(target: Any, fieldName: String) {
        val runnable = target.javaClass.getDeclaredField(fieldName).apply {
            isAccessible = true
        }.get(target) as Runnable
        runnable.run()
    }

    private fun setPrivateLong(target: Any, fieldName: String, value: Long) {
        target.javaClass.getDeclaredField(fieldName).apply {
            isAccessible = true
            setLong(target, value)
        }
    }

    private fun getPrivateLong(target: Any, fieldName: String): Long {
        return target.javaClass.getDeclaredField(fieldName).apply {
            isAccessible = true
        }.getLong(target)
    }

    private fun getPrivateBoolean(target: Any, fieldName: String): Boolean {
        return target.javaClass.getDeclaredField(fieldName).apply {
            isAccessible = true
        }.getBoolean(target)
    }

    private fun getPrivateFloat(target: Any, fieldName: String): Float {
        return target.javaClass.getDeclaredField(fieldName).apply {
            isAccessible = true
        }.getFloat(target)
    }

    private fun setPrivateField(target: Any, fieldName: String, value: Any?) {
        target.javaClass.getDeclaredField(fieldName).apply {
            isAccessible = true
            set(target, value)
        }
    }

    private fun testStroke(id: Int, bounds: RectF): Stroke {
        return Stroke(
            id = id,
            points = listOf(
                StrokePoint(bounds.left, bounds.top, 1f, 0L),
                StrokePoint(bounds.right, bounds.bottom, 1f, 8L),
            ),
            inkStroke = allocateWithoutConstructor(androidx.ink.strokes.Stroke::class.java),
            brush = Brush(ToolType.PEN, android.graphics.Color.BLACK, 4f, 1f),
            pageIndex = 0,
            bounds = bounds,
            coordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        return (unsafeField.get(null) as sun.misc.Unsafe).allocateInstance(clazz) as T
    }

    private fun pdfConfiguredHistoryCanvasView(): HistoryCanvasView {
        val view = testHistoryCanvasView()
        view.noteId = 1L
        view.pageContents = pdfPageContents(1)
        setPrivateField(view, "pdfCallbacksAccepted", true)
        return view
    }

    private fun pdfSnapshotEvent(
        requestClass: PdfRenderRequestClass,
    ): PdfSnapshotCachedEvent {
        val identity = PdfPageIdentity(
            noteId = 1L,
            sourcePath = "doc.pdf",
            pageIndex = 0,
        )
        return PdfSnapshotCachedEvent(
            cacheKey = PdfBitmapCacheKey(
                identity = identity,
                sourceRevision = PdfSourceRevision.unversioned(identity.sourcePath),
                widthPx = 256,
                heightPx = 256,
                quality = PdfRenderQuality.HIGH,
                scaleBucket = 2f,
                isWholePage = false,
            ),
            viewportId = 7L,
            generation = 1L,
            requestClass = requestClass,
            visible = !requestClass.isSpeculative,
            canvasPageIndex = 0,
        )
    }

    private fun pdfPageContents(count: Int): List<PageContentData> = (0 until count).map { pageIndex ->
        PageContentData(
            pageIndex = pageIndex,
            type = PageContentType.PDF,
            sourcePath = "doc.pdf",
            sourcePageIndex = pageIndex,
            sourcePageWidth = 100f,
            sourcePageHeight = 100f,
        )
    }

    private class RecordingCanvas(
        bitmap: Bitmap,
        private val events: MutableList<String>,
        private val clearRects: MutableList<RectF>,
    ) : Canvas(bitmap) {
        private val bitmapWidth = bitmap.width.toFloat()
        private val bitmapHeight = bitmap.height.toFloat()

        override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: android.graphics.Paint) {
            if (left >= 0f && top >= 0f && right <= bitmapWidth && bottom <= bitmapHeight) {
                clearRects += RectF(left, top, right, bottom)
                events += "clear"
            }
            super.drawRect(left, top, right, bottom, paint)
        }
    }

    private class FakeHistoryRenderer(
        private val onRender: (() -> Unit)? = null,
    ) : InkHistoryRenderer {
        var clearCacheCount = 0

        override fun render(
            canvas: Canvas,
            state: InkHistoryRenderState,
            strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        ) {
            onRender?.invoke()
        }

        override fun clearCache() {
            clearCacheCount += 1
        }
    }

    private class RecordingPrefetchHistoryRenderer(
        private val reportExactCoverage: Boolean = false,
    ) : InkHistoryRenderer {
        val prefetchStates = mutableListOf<InkHistoryRenderState>()
        val cancelReasons = mutableListOf<String>()

        override fun render(
            canvas: Canvas,
            state: InkHistoryRenderState,
            strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        ) {
            if (reportExactCoverage) {
                state.onHistoryTileFrameDiagnostics?.invoke(
                    com.lavacrafter.notes.ink.HistoryTileFrameDiagnostics(
                        frameId = state.historyFrameId,
                        visibleTileCount = 1,
                        visibleTileRange = "0,0",
                        renderedCurrentCount = 0,
                        exactHitCount = 1,
                        cacheMissSkipCount = 0,
                        staleResultCount = 0,
                        skippedTileCount = 0,
                        staleTileCount = 0,
                        interacting = false,
                        scaleUnsettled = false,
                        zoomOut = false,
                        viewportRect = state.viewportRect,
                    )
                )
            }
        }

        override fun prefetch(state: InkHistoryRenderState) {
            prefetchStates += state
        }

        override fun cancelPrefetch(reason: String) {
            cancelReasons += reason
        }
    }

    private class ExactMissHistoryRenderer : InkHistoryRenderer {
        val states = mutableListOf<InkHistoryRenderState>()
        var reportExactCoverage = false

        override fun render(
            canvas: Canvas,
            state: InkHistoryRenderState,
            strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        ) {
            states += state
            state.onHistoryTileFrameDiagnostics?.invoke(
                HistoryTileFrameDiagnostics(
                    frameId = state.historyFrameId,
                    visibleTileCount = 1,
                    visibleTileRange = "0,0",
                    renderedCurrentCount = 0,
                    exactHitCount = if (reportExactCoverage) 1 else 0,
                    cacheMissSkipCount = if (reportExactCoverage) 0 else 1,
                    staleResultCount = 0,
                    skippedTileCount = if (reportExactCoverage) 0 else 1,
                    staleTileCount = 0,
                    interacting = false,
                    scaleUnsettled = false,
                    zoomOut = false,
                    viewportRect = state.viewportRect,
                    visibleExactMissTileCount = if (reportExactCoverage) 0 else 1,
                ),
            )
        }
    }

    private class StateRecordingHistoryRenderer : InkHistoryRenderer {
        val states = mutableListOf<InkHistoryRenderState>()

        override fun render(
            canvas: Canvas,
            state: InkHistoryRenderState,
            strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        ) {
            states += state
        }
    }

    private class SettleHandoffHistoryRenderer : InkHistoryRenderer {
        val states = mutableListOf<InkHistoryRenderState>()
        val diagnostics = mutableListOf<HistoryTileFrameDiagnostics>()

        override fun render(
            canvas: Canvas,
            state: InkHistoryRenderState,
            strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        ) {
            states += state
            if (!state.immediateViewportCatchUp) return
            val exactMisses = if (diagnostics.isEmpty()) 1 else 0
            val frameDiagnostics = HistoryTileFrameDiagnostics(
                frameId = state.historyFrameId,
                visibleTileCount = 1,
                visibleTileRange = "0,0",
                renderedCurrentCount = 0,
                exactHitCount = if (exactMisses == 0) 1 else 0,
                cacheMissSkipCount = 0,
                staleResultCount = 0,
                skippedTileCount = 0,
                staleTileCount = 0,
                interacting = state.isInteracting,
                scaleUnsettled = state.viewportScaleUnsettled,
                zoomOut = state.pdfZoomingOutActive,
                viewportRect = state.viewportRect,
                visibleExactMissTileCount = exactMisses,
                visibleTransparentForCorrectnessTileCount = 0,
                presentationGeneration = if (exactMisses == 0) 2L else 1L,
                replacementCommitted = exactMisses == 0,
            )
            diagnostics += frameDiagnostics
            state.onHistoryTileFrameDiagnostics?.invoke(frameDiagnostics)
        }
    }

}
