// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.selection

import androidx.compose.ui.geometry.Offset
import android.view.MotionEvent
import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.SelectionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectionOverlayVisibilityPolicyTest {
    @Test
    fun emptySelectionKeepsOverlayVisibleWhileLassoToolRemainsActive() {
        assertTrue(
            shouldShowSelectionOverlay(
                hasSelectionBounds = false,
                hasLassoPoints = false,
                previewVisible = false,
                isLassoTool = true,
            ),
        )
    }

    @Test
    fun emptySelectionHidesOverlayAfterSwitchingAwayFromLasso() {
        assertFalse(
            shouldShowSelectionOverlay(
                hasSelectionBounds = false,
                hasLassoPoints = false,
                previewVisible = false,
                isLassoTool = false,
            ),
        )
    }

    @Test
    fun selectionRemainsVisibleIndependentOfActiveTool() {
        assertTrue(
            shouldShowSelectionOverlay(
                hasSelectionBounds = true,
                hasLassoPoints = false,
                previewVisible = false,
                isLassoTool = false,
            ),
        )
    }

    @Test
    fun lassoStateCanRestartImmediatelyAfterAnEmptySelection() {
        val controller = SelectionController()
        controller.beginLasso()
        controller.lassoPoints += Offset(10f, 10f)
        controller.finishLasso()
        controller.clearSelection()

        controller.beginLasso()
        controller.lassoPoints += Offset(20f, 20f)

        assertEquals(SelectionMode.LASSOING, controller.mode)
        assertEquals(listOf(Offset(20f, 20f)), controller.lassoPoints)
    }

    @Test
    fun validatedActivePointerContinuesWhenMoveToolClassificationChanges() {
        assertTrue(
            shouldContinueActiveLassoGesture(
                actionMasked = MotionEvent.ACTION_MOVE,
                activePointerId = 7,
                activePointerIndex = 0,
            ),
        )
    }

    @Test
    fun gestureDoesNotContinueWithoutAnActivePointer() {
        assertFalse(
            shouldContinueActiveLassoGesture(
                actionMasked = MotionEvent.ACTION_MOVE,
                activePointerId = -1,
                activePointerIndex = -1,
            ),
        )
    }
}
