// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProfileCanvasAutomationSessionTest {
    @Test fun editFailureCannotBeHiddenBySuccessfulNavigation() {
        val navigation = mapOf<String, Any?>("inputAccepted" to true, "startedAtNanos" to 200L,
            "finishedAtNanos" to 300L, "inputDispatchCount" to 4)
        val edit = mapOf<String, Any?>("inputAccepted" to false, "failureReason" to "not-handled",
            "startedAtNanos" to 100L, "inputDispatchCount" to 6)
        val combined = profileEditThenNavigation(edit, navigation, "write")
        assertEquals(false, combined["inputAccepted"])
        assertEquals("not-handled", combined["failureReason"])
        assertEquals(10, combined["inputDispatchCount"])
        assertEquals(100L, combined["startedAtNanos"])
        assertEquals(0.0002, combined["durationMs"])
        assertEquals(false, profileEditThenNavigation(edit + ("inputAccepted" to true), navigation,
            "erase", "target-not-removed")["inputAccepted"])
    }
    @Test fun eraseSweepMovesInsideTheVisiblePageInsteadOfRepeatingStationaryEvents() {
        for (x in listOf(0f, 44f, 100f)) {
            val start = Offset(x, 10f)
            val end = profileEraseSweepEnd(start, 0f, 100f)
            assertTrue(end.x in 0f..100f)
            assertTrue(end.x != start.x)
            assertEquals(start.y, end.y, 0f)
        }
    }

    @Test fun eraseSweepMustStayClearOfChromeDrawnOverTheCanvas() {
        // Window geometry from a 2026-11-02 device run: the floating toolbar swallowed (725, 157).
        val toolbar = RectF(715f, 91f, 1846f, 178f)
        val chrome = listOf(toolbar)
        assertTrue(!profileSweepClearOf(Offset(725f, 157f), Offset(749f, 157f), chrome))
        // The start alone is clear, but the sweep would end on the toolbar.
        assertTrue(!profileSweepClearOf(Offset(690f, 157f), Offset(714f, 157f), chrome))
        // Within the margin still counts as the chrome's touch target.
        assertTrue(!profileSweepClearOf(Offset(725f, 190f), Offset(749f, 190f), chrome))
        assertTrue(profileSweepClearOf(Offset(668f, 157f), Offset(692f, 157f), chrome))
        assertTrue(profileSweepClearOf(Offset(725f, 200f), Offset(749f, 200f), chrome))
        assertTrue(profileSweepClearOf(Offset(725f, 157f), Offset(749f, 157f), emptyList()))
    }

    @Test fun pinchStartMustBeTheObservedPreparedScale() {
        assertTrue(profileScaleMatches(6.75f, 6.75))
        for (actual in listOf(null, Double.NaN, Double.POSITIVE_INFINITY, 1.86995, 10.0))
            assertTrue(!profileScaleMatches(actual, 6.75))
    }

    @Test
    fun eraserAdmissionRequiresProductionToolPointerAndResolvedPageNotJustDeletion() {
        val state = mapOf("selectedToolType" to "ERASER", "eraserActive" to true,
            "activeInputPointerId" to 0, "activeInputPageIndex" to 0, "inputOwner" to "None")
        assertTrue(profileStylusAdmissionObserved(true, 0, state))
        for ((field, invalid) in listOf("selectedToolType" to "PEN", "eraserActive" to false,
            "activeInputPointerId" to 1, "activeInputPageIndex" to null, "activeInputPageIndex" to -1)) {
            assertTrue(!profileStylusAdmissionObserved(true, 0, state + (field to invalid)))
        }
        assertTrue(!profileStylusAdmissionObserved(true, 0, mapOf("targetRemoved" to true, "inputOwner" to "Ink")))
        assertTrue(!profileStylusAdmissionObserved(false, 0, state))
        assertTrue(profileStylusAdmissionObserved(false, 0, state + ("inputOwner" to "Ink")))
    }

    @Test
    fun eraseTargetFollowsRealDocumentPointAndRejectsPageGaps() {
        val surface = RectF(140f, 80f, 740f, 580f)
        val viewport = CanvasViewportTransform(2f, 0f, 0f,
            screenOriginDocumentX = 100.0, screenOriginDocumentY = 200.0)
        val page = RectF(0f, 0f, 800f, 1000f)
        val writable = RectF(172f, 112f, 708f, 548f)
        val point = profileEditPointInWindow(androidx.compose.ui.geometry.Offset(150f, 250f), page, viewport, surface, writable)!!
        assertEquals(240f, point.x, 0f)
        assertEquals(180f, point.y, 0f)
        assertNull(profileEditPointInWindow(androidx.compose.ui.geometry.Offset(150f, 1050f), page, viewport, surface, writable))
        assertNull(profileEditPointInWindow(androidx.compose.ui.geometry.Offset(100f, 200f), page, viewport, surface, writable))
    }

    private val layout = PageLayout(
        pageSpecs = listOf(
            PageSpec(0, 1L, 0f, 1_000f, 800f, 1_000f, PageContentData(pageIndex = 0)),
            PageSpec(1, 2L, 1_100f, 2_100f, 800f, 1_000f, PageContentData(pageIndex = 1)),
        ),
        pageGapPx = 100f,
    )

    @Test
    fun pageBoundsFollowPanZoomAndRootOffsetRatherThanFullCanvasBounds() {
        val surface = RectF(140f, 80f, 1_740f, 980f)
        val viewport = CanvasViewportTransform(
            scale = 1.25f,
            offsetX = 0f,
            offsetY = 0f,
            screenOriginDocumentX = -80.0,
            screenOriginDocumentY = 200.0,
        )

        val writable = requireNotNull(visibleWritablePageBoundsInRoot(layout, viewport, surface))

        assertEquals(272f, writable.left, 0.001f)
        assertEquals(112f, writable.top, 0.001f)
        assertEquals(1_208f, writable.right, 0.001f)
        assertEquals(948f, writable.bottom, 0.001f)
        assertTrue(writable.right < surface.right)
    }

    @Test
    fun prefersVisiblePageOverGapAndReturnsNullWhenAllPagesAreOffscreen() {
        val surface = RectF(0f, 0f, 900f, 700f)
        val secondPage = visibleWritablePageBoundsInRoot(
            layout,
            CanvasViewportTransform(1f, 0f, 0f, screenOriginDocumentX = 0.0, screenOriginDocumentY = 1_050.0),
            surface,
        )
        assertEquals(82f, requireNotNull(secondPage).top, 0.001f)

        assertNull(
            visibleWritablePageBoundsInRoot(
                layout,
                CanvasViewportTransform(1f, 0f, 0f, screenOriginDocumentX = 0.0, screenOriginDocumentY = 2_200.0),
                surface,
            ),
        )
    }
}
