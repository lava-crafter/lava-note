package com.lavacrafter.notes.canvas.ui

import com.lavacrafter.notes.HistoryCanvasView
import com.lavacrafter.notes.canvas.scene.CanvasDocumentContentView
import com.lavacrafter.notes.ink.InkBackendFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasPersistentLayerHostTest {
    @Test
    fun persistentChildrenHaveFixedPhysicalOrder() {
        val host = CanvasPersistentLayerHost(
            context = RuntimeEnvironment.getApplication(),
            historyViewFactory = { context ->
                HistoryCanvasView(
                    context = context,
                    historyRenderer = InkBackendFactory.createBackgroundOnlyHistoryRenderer(),
                )
            },
        )

        assertEquals(3, host.childCount)
        assertSame(host.backgroundView, host.getChildAt(0))
        assertSame(host.contentView, host.getChildAt(1))
        assertSame(host.historyView, host.getChildAt(2))
        assertEquals(HistoryCanvasView::class.java, host.getChildAt(0)::class.java)
        assertEquals(CanvasDocumentContentView::class.java, host.getChildAt(1)::class.java)
        assertEquals(HistoryCanvasView::class.java, host.getChildAt(2)::class.java)
    }
}
