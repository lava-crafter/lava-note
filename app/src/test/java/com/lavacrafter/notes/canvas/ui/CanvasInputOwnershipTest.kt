// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasInputOwnershipTest {
    @Test
    fun onlyActiveStylusMovesWithoutDiagnosticsUseTheDirectRoute() {
        assertTrue(shouldDirectDispatchActiveStylusMove(true, isMove = true, diagnosticsEnabled = false))
        assertFalse(shouldDirectDispatchActiveStylusMove(false, isMove = true, diagnosticsEnabled = false))
        assertFalse(shouldDirectDispatchActiveStylusMove(true, isMove = false, diagnosticsEnabled = false))
        assertFalse(shouldDirectDispatchActiveStylusMove(true, isMove = true, diagnosticsEnabled = true))
    }

    @Test
    fun stylusAndEraserDownInGutterAlwaysRouteToInk() {
        assertEquals(CanvasInputOwner.Ink, canvasInputOwnerForDown(true, true, true))
    }

    @Test
    fun onlyTouchDownInInteractiveGutterRoutesToFastScroll() {
        assertEquals(CanvasInputOwner.FastScroll, canvasInputOwnerForDown(false, true, true))
        assertEquals(CanvasInputOwner.Ink, canvasInputOwnerForDown(false, true, false))
    }

    @Test
    fun palmTouchCannotOwnFastScrollOrMath() {
        assertEquals(CanvasInputOwner.Palm, canvasInputOwnerForDown(false, true, true, mathOwnsDown = true, isPalmLikeTouch = true))
        val ownership = CanvasInputOwnership()
        assertEquals(CanvasInputOwner.FastScroll, ownership.route(CanvasPointerAction.Down, 1, false, true, true))
        assertEquals(CanvasInputOwner.Palm, ownership.route(CanvasPointerAction.Move, 1, isPalmLikeTouch = true))
        assertEquals(CanvasInputOwner.Palm, ownership.route(CanvasPointerAction.Up, 1))
    }

    @Test
    fun mathOwnershipIsBelowStylusAndFastScrollAndPersists() {
        assertEquals(CanvasInputOwner.Ink, canvasInputOwnerForDown(true, false, false, mathOwnsDown = true))
        assertEquals(CanvasInputOwner.FastScroll, canvasInputOwnerForDown(false, true, true, mathOwnsDown = true))

        val ownership = CanvasInputOwnership()
        assertEquals(CanvasInputOwner.Math, ownership.route(CanvasPointerAction.Down, pointerId = 1, mathOwnsDown = true))
        assertEquals(CanvasInputOwner.Math, ownership.route(CanvasPointerAction.Move, pointerId = 1))
        assertEquals(CanvasInputOwner.Math, ownership.route(CanvasPointerAction.Up, pointerId = 1))
        assertEquals(CanvasInputOwner.Ink, ownership.route(CanvasPointerAction.Down, pointerId = 2))
    }

    @Test
    fun inkOwnershipPersistsAfterEnteringGutterThroughUpAndCancel() {
        val ownership = CanvasInputOwnership()

        assertEquals(CanvasInputOwner.Ink, ownership.route(CanvasPointerAction.Down, 1, false, false, true))
        assertEquals(CanvasInputOwner.Ink, ownership.route(CanvasPointerAction.Move, 1, false, true, true))
        assertEquals(CanvasInputOwner.Ink, ownership.route(CanvasPointerAction.Up, 1, false, true, true))
        assertEquals(CanvasInputOwner.Ink, ownership.route(CanvasPointerAction.Down, 2, false, false, true))
        assertEquals(CanvasInputOwner.Ink, ownership.route(CanvasPointerAction.Move, 2, false, true, true))
        assertEquals(CanvasInputOwner.Ink, ownership.route(CanvasPointerAction.Cancel, 2, false, true, true))
        assertEquals(CanvasInputOwner.FastScroll, ownership.route(CanvasPointerAction.Down, 3, false, true, true))
    }

    @Test
    fun fastScrollOwnershipCleansUpOnUp() {
        val ownership = CanvasInputOwnership()

        assertEquals(CanvasInputOwner.FastScroll, ownership.route(CanvasPointerAction.Down, 7, false, true, true))
        assertEquals(CanvasInputOwner.FastScroll, ownership.route(CanvasPointerAction.Up, 7))
        assertEquals(CanvasInputOwner.Ink, ownership.route(CanvasPointerAction.Down, 8, false, true, false))
    }

    @Test
    fun secondaryPointerUpDoesNotClearPrimaryFastScrollOwnership() {
        val ownership = CanvasInputOwnership()

        assertEquals(CanvasInputOwner.FastScroll, ownership.route(CanvasPointerAction.Down, 7, false, true, true))
        assertEquals(CanvasInputOwner.FastScroll, ownership.route(CanvasPointerAction.Up, 8))
        assertEquals(CanvasInputOwner.FastScroll, ownership.route(CanvasPointerAction.Move, 7))
        assertEquals(CanvasInputOwner.FastScroll, ownership.route(CanvasPointerAction.Up, 7))
        assertEquals(CanvasInputOwner.Ink, ownership.route(CanvasPointerAction.Down, 9))
    }

    @Test
    fun stylusCanTakeOverAnExistingFastScrollStream() {
        val ownership = CanvasInputOwnership()

        assertEquals(CanvasInputOwner.FastScroll, ownership.route(CanvasPointerAction.Down, 7, false, true, true))
        assertEquals(CanvasInputOwner.Ink, ownership.route(CanvasPointerAction.Down, 8, isStylusOrEraser = true))
        assertEquals(CanvasInputOwner.Ink, ownership.route(CanvasPointerAction.Move, 8))
        assertEquals(CanvasInputOwner.Ink, ownership.route(CanvasPointerAction.Up, 8))
    }

    @Test
    fun fastScrollPresentationHasNoGracePeriodAndDragKeepsItActive() {
        val scrolling = canvasFastScrollPresentation(verticalScrollActive = true, fastScrollDragActive = false)
        val stopped = canvasFastScrollPresentation(verticalScrollActive = false, fastScrollDragActive = false)
        val dragging = canvasFastScrollPresentation(verticalScrollActive = false, fastScrollDragActive = true)

        assertTrue(scrolling.visible)
        assertTrue(scrolling.interactive)
        assertFalse(stopped.visible)
        assertFalse(stopped.interactive)
        assertTrue(dragging.visible)
        assertTrue(dragging.interactive)
    }

}
