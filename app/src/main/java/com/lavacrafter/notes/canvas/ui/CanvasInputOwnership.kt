// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

/** The active route; authoritative Palm takeover may replace a non-Ink owner after DOWN. */
internal enum class CanvasInputOwner {
    None,
    Ink,
    Math,
    FastScroll,
    Palm,
}

internal enum class CanvasPointerAction {
    Down,
    Move,
    Up,
    Cancel,
    Other,
}

/** Cancellation terminates ownership; it is not evidence of a newly arriving palm. */
internal fun fastScrollContactRequiresPalmVeto(
    action: CanvasPointerAction,
    contactAccepted: Boolean,
    palmIntentRejected: Boolean,
    multiContact: Boolean,
): Boolean = action != CanvasPointerAction.Cancel &&
    ((!contactAccepted && palmIntentRejected) || multiContact)

/** Active stylus moves cannot change ownership; diagnostics deliberately retain the full route. */
internal fun shouldDirectDispatchActiveStylusMove(
    activeStylusStroke: Boolean,
    isMove: Boolean,
    diagnosticsEnabled: Boolean,
): Boolean = activeStylusStroke && isMove && !diagnosticsEnabled

internal fun canvasInputOwnerForDown(
    isStylusOrEraser: Boolean,
    isFastScrollGutterHit: Boolean,
    fastScrollInteractive: Boolean,
    mathOwnsDown: Boolean = false,
    isPalmLikeTouch: Boolean = false,
): CanvasInputOwner {
    return when {
        isPalmLikeTouch -> CanvasInputOwner.Palm
        isStylusOrEraser -> CanvasInputOwner.Ink
        isFastScrollGutterHit && fastScrollInteractive -> CanvasInputOwner.FastScroll
        mathOwnsDown -> CanvasInputOwner.Math
        else -> CanvasInputOwner.Ink
    }
}

/** Keeps an accepted primary pointer stream on its original route through UP or CANCEL. */
internal class CanvasInputOwnership {
    private var activeOwner = CanvasInputOwner.None
    private var activePointerId: Int? = null

    fun activeOwner(): CanvasInputOwner = activeOwner

    fun route(
        action: CanvasPointerAction,
        pointerId: Int,
        isStylusOrEraser: Boolean = false,
        isFastScrollGutterHit: Boolean = false,
        fastScrollInteractive: Boolean = false,
        mathOwnsDown: Boolean = false,
        isPalmLikeTouch: Boolean = false,
    ): CanvasInputOwner {
        val owner = when (action) {
            CanvasPointerAction.Down -> canvasInputOwnerForDown(
                isStylusOrEraser = isStylusOrEraser,
                isFastScrollGutterHit = isFastScrollGutterHit,
                fastScrollInteractive = fastScrollInteractive,
                mathOwnsDown = mathOwnsDown,
                isPalmLikeTouch = isPalmLikeTouch,
            ).also {
                activeOwner = it
                activePointerId = pointerId
            }
            else -> if (isPalmLikeTouch && activeOwner != CanvasInputOwner.Ink) {
                CanvasInputOwner.Palm.also { activeOwner = it }
            } else {
                activeOwner
            }
        }
        if (action == CanvasPointerAction.Cancel ||
            (action == CanvasPointerAction.Up && pointerId == activePointerId)
        ) {
            activeOwner = CanvasInputOwner.None
            activePointerId = null
        }
        return owner
    }
}

internal data class CanvasFastScrollPresentation(
    val visible: Boolean,
    val interactive: Boolean,
)

/** Visibility and hit-testing have separate state, but share only real scrolling activity. */
internal fun canvasFastScrollPresentation(
    verticalScrollActive: Boolean,
    fastScrollDragActive: Boolean,
): CanvasFastScrollPresentation {
    val active = verticalScrollActive || fastScrollDragActive
    return CanvasFastScrollPresentation(visible = active, interactive = active)
}
