package com.lavacrafter.notes

import android.graphics.Canvas
import android.graphics.RectF
import android.util.Size
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.ink.InkHistoryRenderer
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
    fun externalInvalidationDisabledSuppressesLegacySetterInvalidation() {
        val view = testHistoryCanvasView()
        val shadow = shadowOf(view)
        view.externalInvalidationDisabled = true

        shadow.clearWasInvalidated()
        view.canvasConfig = CanvasConfig(format = CanvasFormat.A4)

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
    fun snapshotRenderStateAllowsAllVisiblePagesWhenStable() {
        val view = testHistoryCanvasView()
        val layout = PageLayout.build(
            pageContents = emptyList(),
            defaultPageWidthPx = 100f,
            defaultPageHeightPx = 100f,
            pageGapPx = 10f,
            minimumPageCount = 5,
        )

        view.initData(DrawingData())
        view.pageLayout = layout
        view.viewportRect = RectF(0f, 95f, 100f, 225f)
        setPrivateLong(view, "lastViewportTransformUpdateUptimeMs", -1_000L)

        assertEquals(setOf(0, 1, 2), view.snapshotRenderState()?.pdfHighQualityAllowedPages)
    }

    @Test
    fun snapshotRenderStateDisablesHighQualityPagesWhileInteracting() {
        val view = testHistoryCanvasView()
        val layout = PageLayout.build(
            pageContents = emptyList(),
            defaultPageWidthPx = 100f,
            defaultPageHeightPx = 100f,
            pageGapPx = 10f,
            minimumPageCount = 3,
        )

        view.initData(DrawingData())
        view.pageLayout = layout
        view.viewportRect = RectF(0f, 0f, 100f, 220f)
        view.setInteracting(true)

        assertEquals(emptySet<Int>(), view.snapshotRenderState()?.pdfHighQualityAllowedPages)
    }

    @Test
    fun snapshotRenderStateDisablesHighQualityPagesWhenScaleUnsettled() {
        val view = testHistoryCanvasView()
        val layout = PageLayout.build(
            pageContents = emptyList(),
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

        assertEquals(emptySet<Int>(), view.snapshotRenderState()?.pdfHighQualityAllowedPages)
    }

    @Test
    fun snapshotRenderStateRespectsRenderPageBackgroundsInput() {
        val view = testHistoryCanvasView()

        view.applyRenderInputs(renderInputs(DrawingData()).copy(renderPageBackgrounds = false))

        assertFalse(view.snapshotRenderState()!!.renderPageBackgrounds)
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
    fun appendTileMutationDisabledByDefaultBuildFlag() {
        val view = testHistoryCanvasView()
        setPrivateField(
            target = view,
            fieldName = "pendingHistoryInvalidationScope",
            value = HistoryInvalidationScope.strokeAdded(testStroke(id = 7, bounds = RectF(0f, 0f, 10f, 10f))),
        )

        val mutation = invokePrivateWithResult<Any?>(view, "resolveHistoryTileAppendMutation", Long::class.javaPrimitiveType!!, 1L)

        assertNull(mutation)
    }

    private fun renderInputs(drawingData: DrawingData): HistoryCanvasRenderInputs {
        return HistoryCanvasRenderInputs(
            drawingData = drawingData,
            canvasConfig = CanvasConfig(),
            canvasDimensions = Size(100, 100),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
            renderScaleBucket = 1f,
            renderPageBackgrounds = true,
            viewportRect = RectF(0f, 0f, 100f, 100f),
            pageLayout = null,
            pageGapPx = 0f,
            noteId = 1L,
            pageContents = emptyList(),
            imageObjects = emptyList(),
            noteContentFileStore = null,
        )
    }

    private fun testHistoryCanvasView(): HistoryCanvasView {
        return HistoryCanvasView(
            context = RuntimeEnvironment.getApplication(),
            historyRenderer = FakeHistoryRenderer(),
        )
    }

    private fun invokePrivate(target: Any, methodName: String) {
        target.javaClass.getDeclaredMethod(methodName).apply {
            isAccessible = true
            invoke(target)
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

    private class FakeHistoryRenderer : InkHistoryRenderer {
        override fun render(
            canvas: Canvas,
            state: InkHistoryRenderState,
            strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        ) = Unit
    }

}
