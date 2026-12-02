// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test
    fun lineAndCircleLabelValuesStayInContentCoordinates() {
        val line = GeoObject.LineSegment(0.0, 0.0, 3.0, 4.0)
        val circle = GeoObject.Circle(0.0, 0.0, 2.5)

        assertEquals(5.0, line.labelLength(), 0.0)
        assertEquals(2.5, circle.labelRadius(), 0.0)
    }

    @Test
    fun lineLabelAnchorUsesOnlyVisibleCroppedSegment() {
        val viewport = rect(-4f, -4f, 4f, 4f)
        val crossingLine = GeoObject.LineSegment(-8.0, 2.0, 8.0, 2.0)
        val outsideLine = GeoObject.LineSegment(7.0, -2.0, 9.0, 2.0)

        assertEquals(Offset(0f, 2f), visibleLineLabelAnchor(crossingLine, viewport))
        assertNull(visibleLineLabelAnchor(outsideLine, viewport))
    }

    @Test
    fun circleLabelAnchorMustBelongToVisibleCrop() {
        val viewport = rect(-4f, -4f, 4f, 4f)
        val partiallyVisible = GeoObject.Circle(5.0, 0.0, 2.0)
        val outside = GeoObject.Circle(8.0, 0.0, 1.0)

        assertEquals(Offset(4f, 0f), visibleCircleLabelAnchor(partiallyVisible, viewport))
        assertNull(visibleCircleLabelAnchor(outside, viewport))
    }

    @Test
    fun visibleGraphAxisRangeIntersectsReversedDomain() {
        val graph = GeoObject.FunctionGraph("0", domainStart = 3.0, domainEnd = -2.0)

        val range = requireNotNull(resolveVisibleGraphAxisRange(graph, -1f, 4f))

        assertEquals(-1f, range.start, 0f)
        assertEquals(3f, range.end, 0f)
    }

    @Test
    fun visibleGraphAxisRangeRejectsDisjointDomainUnlessOutsideModeIgnoresIt() {
        val graph = GeoObject.FunctionGraph("0", domainStart = 10.0, domainEnd = 20.0)

        assertNull(resolveVisibleGraphAxisRange(graph, -4f, 4f))
        val outsideRange = requireNotNull(resolveVisibleGraphAxisRange(graph, -4f, 4f, ignoreDomain = true))
        assertEquals(-4f, outsideRange.start, 0f)
        assertEquals(4f, outsideRange.end, 0f)
    }

    @Test
    fun outsideBoundsModeRequiresTransparentFunctionWithoutGridOrAxis() {
        val graph = GeoObject.FunctionGraph("0")
        val outsideWidget = MathWidget(
            geoObjects = listOf(graph),
            backgroundColor = android.graphics.Color.TRANSPARENT,
            gridVisible = false,
            axisVisible = false,
        )

        assertTrue(outsideWidget.rendersFunctionOutsideBounds())
        assertFalse(outsideWidget.copy(gridVisible = true).rendersFunctionOutsideBounds())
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
