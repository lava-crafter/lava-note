// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.view.MotionEvent
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.motionEventSpy
import com.lavacrafter.notes.manager.isSamsungSpenLike

/**
 * For a panel in a window of its own, whose events the activity does not get: a pen on it still counts as there,
 * so the hand that holds it takes no focus on the page below.
 */
@OptIn(ExperimentalComposeUiApi::class)
internal fun Modifier.penCountsInWindowBelow(pen: WindowPenPresence = WindowStylusSignals.pen): Modifier = composed {
    val onPanel = remember(pen) { booleanArrayOf(false) }
    // A panel that closes under the pen does not get the end of its hover or contact.
    DisposableEffect(pen) { onDispose { if (onPanel[0]) pen.clear() } }
    motionEventSpy { event ->
        // Fingers are left out: those on the page below have a stream of their own.
        if (StylusInputPolicy.isStylusLike(event, event.actionIndex, ::isSamsungSpenLike)) {
            pen.onWindowEvent(event)
            onPanel[0] = when (event.actionMasked) {
                MotionEvent.ACTION_HOVER_EXIT, MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> false
                else -> true
            }
        }
    }
}
