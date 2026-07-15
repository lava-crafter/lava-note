package com.lavacrafter.notes.canvas.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasInputOwnershipTest {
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
    fun mathOwnershipIsBelowStylusAndFastScrollAndPersists() {
        assertEquals(CanvasInputOwner.Ink, canvasInputOwnerForDown(true, false, false, mathOwnsDown = true))
        assertEquals(CanvasInputOwner.FastScroll, canvasInputOwnerForDown(false, true, true, mathOwnsDown = true))

        val ownership = CanvasInputOwnership()
        assertEquals(CanvasInputOwner.Math, ownership.route(CanvasPointerAction.Down, mathOwnsDown = true))
        assertEquals(CanvasInputOwner.Math, ownership.route(CanvasPointerAction.Move))
        assertEquals(CanvasInputOwner.Math, ownership.route(CanvasPointerAction.Up))
        assertEquals(CanvasInputOwner.Ink, ownership.route(CanvasPointerAction.Down))
    }

    @Test
    fun inkOwnershipPersistsAfterEnteringGutterThroughUpAndCancel() {
        val ownership = CanvasInputOwnership()

        assertEquals(CanvasInputOwner.Ink, ownership.route(CanvasPointerAction.Down, false, false, true))
        assertEquals(CanvasInputOwner.Ink, ownership.route(CanvasPointerAction.Move, false, true, true))
        assertEquals(CanvasInputOwner.Ink, ownership.route(CanvasPointerAction.Up, false, true, true))
        assertEquals(CanvasInputOwner.Ink, ownership.route(CanvasPointerAction.Down, false, false, true))
        assertEquals(CanvasInputOwner.Ink, ownership.route(CanvasPointerAction.Move, false, true, true))
        assertEquals(CanvasInputOwner.Ink, ownership.route(CanvasPointerAction.Cancel, false, true, true))
        assertEquals(CanvasInputOwner.FastScroll, ownership.route(CanvasPointerAction.Down, false, true, true))
    }

    @Test
    fun fastScrollOwnershipCleansUpOnUp() {
        val ownership = CanvasInputOwnership()

        assertEquals(CanvasInputOwner.FastScroll, ownership.route(CanvasPointerAction.Down, false, true, true))
        assertEquals(CanvasInputOwner.FastScroll, ownership.route(CanvasPointerAction.Up))
        assertEquals(CanvasInputOwner.Ink, ownership.route(CanvasPointerAction.Down, false, true, false))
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

    @Test
    fun indicatorAcceptsTouchOnly() {
        assertTrue(acceptsFastScrollPointer(isTouch = true))
        assertFalse(acceptsFastScrollPointer(isTouch = false))
    }
}
