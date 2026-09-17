package com.lavacrafter.notes.math

import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MathOverlayGeometryTest {

    @Test
    fun functionLabelSearchRejectsWidgetOutsideViewport() {
        val widget = MathWidget(bounds = rect(200f, 200f, 300f, 300f))

        assertNull(widget.functionLabelSearchDocumentRect(rect(0f, 0f, 100f, 100f)))
    }

    @Test
    fun functionLabelSearchIsClippedToVisibleWidgetBounds() {
        val widget = MathWidget(bounds = rect(50f, 50f, 150f, 150f))

        val searchRect = requireNotNull(
            widget.functionLabelSearchDocumentRect(rect(100f, 0f, 200f, 120f)),
        )

        assertEquals(100f, searchRect.left, 0.001f)
        assertEquals(50f, searchRect.top, 0.001f)
        assertEquals(150f, searchRect.right, 0.001f)
        assertEquals(120f, searchRect.bottom, 0.001f)
    }

    private fun rect(left: Float, top: Float, right: Float, bottom: Float): RectF {
        return RectF().apply {
            this.left = left
            this.top = top
            this.right = right
            this.bottom = bottom
        }
    }
}
