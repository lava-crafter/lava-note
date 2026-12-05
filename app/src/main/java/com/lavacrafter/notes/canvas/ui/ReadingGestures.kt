// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import com.lavacrafter.notes.workspace.ReadingViewportPolicy
import kotlin.math.abs

/** What the reading surface does with touches; [ReadingGestures] decides which applies. */
internal interface ReadingGestureCallbacks {
    /** Zooms or pans the page; returns the horizontal pan, in px, the page could not take at its edge. */
    fun onTransform(centroid: Offset, pan: Offset, zoom: Float): Float

    /** A sideways page drag moved; [rawOffsetPx] is the whole drag so far. */
    fun onSwipe(rawOffsetPx: Float)

    /** A sideways page drag ended with every finger lifted. */
    fun onSwipeEnd(rawOffsetPx: Float, velocityPxPerSecond: Float)

    /**
     * A sideways page drag ended without turning the page: a second finger turned it into a zoom,
     * or the system took the touch away. The page goes back into place.
     */
    fun onSwipeCancel()

    /** A tap in a side third: -1 left, 1 right. Fires at once, without waiting for a double tap. */
    fun onSideTap(zone: Int)

    fun onCenterTap()

    fun onCenterDoubleTap()

    /** Any finger touched the surface. */
    fun onInteraction()
}

/** How one touch, from the first finger down to the last finger up, ended. */
private enum class ReadingTouch { Tap, LongPress, Moved, Claimed, Cancelled }

/**
 * Reading surface touch handling: one finger drags the page sideways to turn it (after a zoomed page
 * has panned to its edge), two fingers zoom, a tap in the left or right third turns the page, a tap in
 * the centre third toggles the controls and a double tap there fits the page. A press held past the
 * long press timeout is not a tap.
 */
internal fun Modifier.readingGestures(
    key: Any?,
    callbacks: () -> ReadingGestureCallbacks,
): Modifier = pointerInput(key) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val target = callbacks()
        target.onInteraction()
        if (trackReadingTouch(down, target) != ReadingTouch.Tap) return@awaitEachGesture

        val zone = ReadingViewportPolicy.tapZone(down.position.x, size.width.toFloat())
        if (zone != 0) {
            target.onSideTap(zone)
            return@awaitEachGesture
        }
        val second = withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) {
            awaitFirstDown(requireUnconsumed = false)
        }
        if (second == null) {
            target.onCenterTap()
            return@awaitEachGesture
        }
        target.onInteraction()
        // Only a second tap in the centre makes a double tap. Anything else ends the first tap as a
        // plain one, and the second touch still drags, zooms or turns the page as it would on its own.
        var firstTapDone = false
        val finishFirstTap = {
            if (!firstTapDone) {
                firstTapDone = true
                target.onCenterTap()
            }
        }
        val secondZone = ReadingViewportPolicy.tapZone(second.position.x, size.width.toFloat())
        if (secondZone != 0) finishFirstTap()
        val outcome = trackReadingTouch(second, target, onGestureStart = finishFirstTap)
        when {
            outcome != ReadingTouch.Tap -> finishFirstTap()
            secondZone != 0 -> target.onSideTap(secondZone)
            else -> target.onCenterDoubleTap()
        }
    }
}

/**
 * Follows one touch until every finger has lifted, panning, zooming and swiping the page on the way.
 * [onGestureStart] runs once, when the touch turns out to be a drag or a pinch rather than a tap.
 */
private suspend fun AwaitPointerEventScope.trackReadingTouch(
    down: PointerInputChange,
    target: ReadingGestureCallbacks,
    onGestureStart: () -> Unit = {},
): ReadingTouch {
    // A control drawn over the page (exit, fit, the page slider, the bars) handles its own touches.
    var claimedByChild = down.isConsumed
    val slop = viewConfiguration.touchSlop
    val velocity = VelocityTracker().apply { addPointerInputChange(down) }
    var pastSlop = false
    var slopPan = Offset.Zero
    var slopZoom = 1f
    var multiTouch = false
    // Decided once, when the touch passes the slop, so a wavering drag does not flip between pan and swipe.
    var horizontalDrag = false
    var swiping = false
    var swipeOffset = 0f
    var tracked = down.id

    while (true) {
        val event = awaitPointerEvent()
        val pressed = event.changes.filter { it.pressed }
        if (pressed.isEmpty()) {
            // When the system takes the touch away (ACTION_CANCEL), Compose lifts every pointer in one
            // event whose changes arrive already consumed. A real lift arrives unconsumed.
            if (event.changes.all { it.isConsumed }) {
                if (swiping) target.onSwipeCancel()
                return ReadingTouch.Cancelled
            }
            event.changes.firstOrNull { it.id == tracked }?.let(velocity::addPointerInputChange)
            val heldMillis = event.changes.maxOf { it.uptimeMillis } - down.uptimeMillis
            return when {
                swiping -> {
                    target.onSwipeEnd(swipeOffset, velocity.calculateVelocity().x)
                    ReadingTouch.Moved
                }
                claimedByChild -> ReadingTouch.Claimed
                pastSlop || multiTouch -> ReadingTouch.Moved
                heldMillis >= viewConfiguration.longPressTimeoutMillis -> ReadingTouch.LongPress
                else -> ReadingTouch.Tap
            }
        }
        if (event.changes.any { it.isConsumed }) claimedByChild = true
        if (pressed.size > 1) multiTouch = true
        val zoom = event.calculateZoom()
        val pan = event.calculatePan()
        if (!pastSlop) {
            slopPan += pan
            slopZoom *= zoom
            val zoomMotion = abs(1f - slopZoom) * event.calculateCentroidSize(useCurrent = false)
            pastSlop = slopPan.getDistance() > slop || (pressed.size > 1 && zoomMotion > slop)
            if (pastSlop) {
                horizontalDrag = abs(slopPan.x) >= abs(slopPan.y)
                onGestureStart()
            }
        }
        if (pressed.none { it.id == tracked }) {
            tracked = pressed.first().id
            velocity.resetTracking()
        }
        event.changes.firstOrNull { it.id == tracked }?.let(velocity::addPointerInputChange)
        if (claimedByChild && !swiping) continue
        if (!pastSlop) continue

        val centroid = event.calculateCentroid()
        if (pressed.size > 1) {
            if (swiping) {
                swiping = false
                target.onSwipeCancel()
                swipeOffset = 0f
            }
            target.onTransform(centroid, pan, zoom)
        } else {
            var pagePan: Offset? = pan
            if (swiping) {
                val next = swipeOffset + pan.x
                if (next * swipeOffset > 0f) {
                    swipeOffset = next
                    target.onSwipe(swipeOffset)
                    pagePan = null
                } else {
                    // Dragged back past where the swipe began: the page pans again and takes the rest.
                    swiping = false
                    swipeOffset = 0f
                    target.onSwipe(0f)
                    pagePan = Offset(next, 0f)
                }
            }
            if (pagePan != null) {
                val unconsumed = target.onTransform(centroid, pagePan, 1f)
                if (unconsumed != 0f && !multiTouch && horizontalDrag) {
                    swiping = true
                    swipeOffset = unconsumed
                    target.onSwipe(swipeOffset)
                }
            }
        }
        event.changes.forEach { if (it.positionChanged()) it.consume() }
    }
}
