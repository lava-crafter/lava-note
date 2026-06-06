package com.lavacrafter.notes

import android.graphics.Canvas
import android.graphics.RectF
import android.util.Size
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.ink.InkHistoryRenderer
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasFormat
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private fun renderInputs(drawingData: DrawingData): HistoryCanvasRenderInputs {
        return HistoryCanvasRenderInputs(
            drawingData = drawingData,
            canvasConfig = CanvasConfig(),
            canvasDimensions = Size(100, 100),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
            renderScaleBucket = 1f,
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

    private class FakeHistoryRenderer : InkHistoryRenderer {
        override fun render(
            canvas: Canvas,
            state: InkHistoryRenderState,
            strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        ) = Unit
    }

}
