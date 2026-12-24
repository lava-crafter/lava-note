// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design.component

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback

/**
 * A long press released in place opens a menu; one that moves first drags. Goes on what holds the
 * items, not on each item: an item that scrolls away during the drag would take the gesture with it.
 * Positions are those of the element this modifies.
 *
 * [onLongPress] says whether there is something to press at a position; if not, the gesture is left
 * alone. After that everything the finger does is consumed, so that nothing scrolls or is tapped.
 * Every [onDragStart] is followed by one [onDragEnd] or [onDragCancel]. A touch that the system
 * cancels neither drops nor opens the menu.
 */
@Composable
internal fun Modifier.longPressMenuOrDrag(
    onLongPress: (Offset) -> Boolean,
    onMenu: () -> Unit,
    onDragStart: (Offset) -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
): Modifier {
    val longPress by rememberUpdatedState(onLongPress)
    val menu by rememberUpdatedState(onMenu)
    val dragStart by rememberUpdatedState(onDragStart)
    val drag by rememberUpdatedState(onDrag)
    val dragEnd by rememberUpdatedState(onDragEnd)
    val dragCancel by rememberUpdatedState(onDragCancel)
    val haptics = LocalHapticFeedback.current
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val pressed = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            if (!longPress(pressed.position)) return@awaitEachGesture
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            var dragging = false
            var finished = false
            try {
                while (true) {
                    // Before the items see it, whose own tap would otherwise follow.
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == pressed.id }
                    // Compose reports a cancelled touch as a release that is consumed already.
                    val cancelled = change != null && !change.pressed && change.isConsumed
                    event.changes.forEach { it.consume() }
                    if (change == null || cancelled) break
                    if (!change.pressed) {
                        finished = true
                        if (dragging) dragEnd() else menu()
                        break
                    }
                    if (!dragging && (change.position - pressed.position).getDistance() > viewConfiguration.touchSlop) {
                        dragging = true
                        dragStart(pressed.position)
                    }
                    if (dragging) drag(change.position)
                }
            } finally {
                if (dragging && !finished) dragCancel()
            }
        }
    }
}

/** How far to scroll in a second while something is held at [y]: faster nearer to an edge, and beyond it. */
internal fun dragScrollSpeed(y: Float, height: Float, edge: Float, maxSpeed: Float): Float = when {
    height <= 0f || edge <= 0f -> 0f
    y < edge -> -maxSpeed * ((edge - y) / edge).coerceAtMost(1f)
    y > height - edge -> maxSpeed * ((y - height + edge) / edge).coerceAtMost(1f)
    else -> 0f
}
