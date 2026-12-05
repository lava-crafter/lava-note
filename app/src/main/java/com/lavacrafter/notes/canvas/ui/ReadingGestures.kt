// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import com.lavacrafter.notes.workspace.ReadingViewportPolicy
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/** What the reading surface does with touches; [ReadingGestures] decides which applies. */
internal interface ReadingGestureCallbacks {
    /** Zooms or pans the page; returns the horizontal pan, in px, the page could not take at its edge. */
    fun onTransform(centroid: Offset, pan: Offset, zoom: Float): Float

    /** A sideways page drag moved; [rawOffsetPx] is the whole drag so far. */
    fun onSwipe(rawOffsetPx: Float)

    /** A sideways page drag ended with every finger lifted. */
    fun onSwipeEnd(rawOffsetPx: Float, velocityPxPerSecond: Float)

    /** A second finger turned a sideways page drag into a zoom; the page goes back into place. */
    fun onSwipeCancel()

    /** A tap in a side third: -1 left, 1 right. Fires at once, without waiting for a double tap. */
    fun onSideTap(zone: Int)

    fun onCenterTap()

    fun onCenterDoubleTap()

    /** Any finger touched the surface. */
    fun onInteraction()
}

/**
 * Reading surface touch handling: one finger drags the page sideways to turn it (after a zoomed page
 * has panned to its edge), two fingers zoom, a tap in the left or right third turns the page, a tap in
 * the centre third toggles the controls and a double tap there fits the page.
 */
internal fun Modifier.readingGestures(
    key: Any?,
    callbacks: () -> ReadingGestureCallbacks,
): Modifier = pointerInput(key) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val target = callbacks()
        target.onInteraction()
        // A control drawn over the page (exit, fit, the page slider) handles its own touches.
        var claimedByChild = down.isConsumed
        val slop = viewConfiguration.touchSlop
        val velocity = VelocityTracker().apply { addPointerInputChange(down) }
        var pastSlop = false
        var slopPan = Offset.Zero
        var slopZoom = 1f
        var multiTouch = false
        var swiping = false
        var swipeOffset = 0f
        var tracked = down.id

        while (true) {
            val event = awaitPointerEvent()
            if (event.changes.any { it.isConsumed }) claimedByChild = true
            val pressed = event.changes.filter { it.pressed }
            if (pressed.isEmpty()) {
                event.changes.firstOrNull { it.id == tracked }?.let(velocity::addPointerInputChange)
                break
            }
            if (pressed.size > 1) multiTouch = true
            val zoom = event.calculateZoom()
            val pan = event.calculatePan()
            if (!pastSlop) {
                slopPan += pan
                slopZoom *= zoom
                val zoomMotion = abs(1f - slopZoom) * event.calculateCentroidSize(useCurrent = false)
                pastSlop = slopPan.getDistance() > slop || (pressed.size > 1 && zoomMotion > slop)
            }
            if (pressed.none { it.id == tracked }) {
                tracked = pressed.first().id
                velocity.resetTracking()
            }
            event.changes.firstOrNull { it.id == tracked }?.let(velocity::addPointerInputChange)
            if (claimedByChild && !swiping) continue
            if (!pastSlop) continue

            if (pressed.size > 1) {
                if (swiping) {
                    swiping = false
                    target.onSwipeCancel()
                    swipeOffset = 0f
                }
                target.onTransform(event.calculateCentroid(), pan, zoom)
            } else if (swiping) {
                swipeOffset += pan.x
                target.onSwipe(swipeOffset)
            } else {
                val unconsumed = target.onTransform(event.calculateCentroid(), pan, 1f)
                if (unconsumed != 0f && !multiTouch && abs(pan.x) >= abs(pan.y)) {
                    swiping = true
                    swipeOffset = unconsumed
                    target.onSwipe(swipeOffset)
                }
            }
            event.changes.forEach { if (it.positionChanged()) it.consume() }
        }

        if (swiping) {
            target.onSwipeEnd(swipeOffset, velocity.calculateVelocity().x)
            return@awaitEachGesture
        }
        if (pastSlop || multiTouch || claimedByChild) return@awaitEachGesture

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
        val secondZone = ReadingViewportPolicy.tapZone(second.position.x, size.width.toFloat())
        // A quick tap on a side right after a centre tap is a page turn, not half a double tap.
        if (secondZone != 0) target.onCenterTap()
        val up = waitForUpOrCancellation()
        if (up == null || (up.position - second.position).getDistance() > slop) return@awaitEachGesture
        up.consume()
        if (secondZone != 0) target.onSideTap(secondZone) else target.onCenterDoubleTap()
    }
}
