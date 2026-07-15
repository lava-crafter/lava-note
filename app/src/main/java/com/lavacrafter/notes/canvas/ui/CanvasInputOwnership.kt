package com.lavacrafter.notes.canvas.ui

/** The route selected for a pointer stream. It is selected only on the initial down event. */
internal enum class CanvasInputOwner {
    None,
    Ink,
    Math,
    FastScroll,
}

internal enum class CanvasPointerAction {
    Down,
    Move,
    Up,
    Cancel,
    Other,
}

internal fun canvasInputOwnerForDown(
    isStylusOrEraser: Boolean,
    isFastScrollGutterHit: Boolean,
    fastScrollInteractive: Boolean,
    mathOwnsDown: Boolean = false,
): CanvasInputOwner {
    return when {
        isStylusOrEraser -> CanvasInputOwner.Ink
        isFastScrollGutterHit && fastScrollInteractive -> CanvasInputOwner.FastScroll
        mathOwnsDown -> CanvasInputOwner.Math
        else -> CanvasInputOwner.Ink
    }
}

/** Keeps an accepted pointer stream on its original route through UP or CANCEL. */
internal class CanvasInputOwnership {
    private var activeOwner = CanvasInputOwner.None

    fun route(
        action: CanvasPointerAction,
        isStylusOrEraser: Boolean = false,
        isFastScrollGutterHit: Boolean = false,
        fastScrollInteractive: Boolean = false,
        mathOwnsDown: Boolean = false,
    ): CanvasInputOwner {
        val owner = when (action) {
            CanvasPointerAction.Down -> canvasInputOwnerForDown(
                isStylusOrEraser = isStylusOrEraser,
                isFastScrollGutterHit = isFastScrollGutterHit,
                fastScrollInteractive = fastScrollInteractive,
                mathOwnsDown = mathOwnsDown,
            ).also { activeOwner = it }
            else -> activeOwner
        }
        if (action == CanvasPointerAction.Up || action == CanvasPointerAction.Cancel) {
            activeOwner = CanvasInputOwner.None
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

/** The indicator deliberately accepts touch streams only. */
internal fun acceptsFastScrollPointer(isTouch: Boolean): Boolean = isTouch
