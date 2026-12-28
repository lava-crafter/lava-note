// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import android.view.MotionEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.motionEventSpy
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import com.lavacrafter.notes.canvas.input.AccidentalTouchConfiguration
import com.lavacrafter.notes.canvas.input.PalmInputConfiguration
import com.lavacrafter.notes.canvas.input.PalmInputPolicy
import com.lavacrafter.notes.canvas.input.StylusInputPolicy
import com.lavacrafter.notes.canvas.input.StylusPresenceTracker
import com.lavacrafter.notes.canvas.input.WindowStylusSignals
import com.lavacrafter.notes.manager.isSamsungSpenLike

/**
 * Tells the hand that lies on a page beside the one being written on from a press that is meant.
 * As on a canvas: a finger does not count while a pen is there, nor where it is as large as a palm.
 */
internal class PalmFilter(private val configuration: PalmInputConfiguration?) {
    private val stylus = StylusPresenceTracker(::isSamsungSpenLike)

    /**
     * When the pen's hover ended last. A touch elsewhere makes the system end it first, at the same
     * instant (seen on a Tab S11), although the pen is still there.
     */
    private var hoverEndedAt: Long? = null

    /** An event of the pen anywhere in the window. */
    fun onPenEvent(event: MotionEvent) {
        hoverEndedAt = event.eventTime.takeIf { event.actionMasked == MotionEvent.ACTION_HOVER_EXIT }
        stylus.onMotionEvent(event)
    }

    fun clear() {
        hoverEndedAt = null
        stylus.clear()
    }

    /** Whether the contact that [event] begins is meant. */
    fun accepts(event: MotionEvent): Boolean =
        StylusInputPolicy.isStylusLike(event, event.actionIndex, ::isSamsungSpenLike) ||
            !stylus.stylusPresent && event.eventTime != hoverEndedAt && (configuration == null || !PalmInputPolicy.isPalmLike(event, event.actionIndex, ::isSamsungSpenLike, configuration))
}

@Composable
internal fun rememberPalmFilter(palmRejectionEnabled: Boolean): PalmFilter {
    val filter = remember(palmRejectionEnabled) { PalmFilter(AccidentalTouchConfiguration.forCurrentDevice().palmInputConfiguration.takeIf { palmRejectionEnabled }) }
    // A window over this one can take the pen's last events.
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(windowFocused, filter) { if (!windowFocused) filter.clear() }
    DisposableEffect(filter) {
        val listener: (MotionEvent) -> Unit = filter::onPenEvent
        WindowStylusSignals.addPenListener(listener)
        onDispose {
            WindowStylusSignals.removePenListener(listener)
            filter.clear()
        }
    }
    return filter
}

/** Calls [onPress] at the start of every press that [filter] accepts on what is inside, which still gets it. */
@OptIn(ExperimentalComposeUiApi::class)
internal fun Modifier.onPressWithin(filter: PalmFilter, onPress: () -> Unit): Modifier = composed {
    val currentOnPress by rememberUpdatedState(onPress)
    val meant = remember(filter) { booleanArrayOf(false) }
    // The spy knows the contact's size and tool, the pointer input which contacts are on this page.
    motionEventSpy { event ->
        meant[0] = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> filter.accepts(event)
            else -> false
        }
    }.pointerInput(filter) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (meant[0] && event.changes.any { it.changedToDownIgnoreConsumed() }) currentOnPress()
            }
        }
    }
}
