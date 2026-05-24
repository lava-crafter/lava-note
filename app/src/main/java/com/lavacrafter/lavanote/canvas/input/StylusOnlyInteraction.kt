package com.lavacrafter.notes.canvas.input

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.PopupProperties

internal fun Modifier.consumeNonStylusPointers(
    enabled: Boolean,
): Modifier {
    if (!enabled) {
        return this
    }
    return pointerInput(enabled) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                event.changes.forEach { change ->
                    if (!StylusInputPolicy.isStylusLike(change.type)) {
                        change.consume()
                    }
                }
            }
        }
    }
}

internal fun Modifier.stylusOnlyInteractionGate(
    enabled: Boolean,
): Modifier {
    return consumeNonStylusPointers(enabled)
}

internal fun stylusOnlyPopupProperties(
    focusable: Boolean = false,
    stylusOnlyInteractionEnabled: Boolean,
): PopupProperties {
    return PopupProperties(
        focusable = focusable,
        dismissOnClickOutside = !stylusOnlyInteractionEnabled,
    )
}

internal fun stylusOnlyDialogProperties(
    stylusOnlyInteractionEnabled: Boolean,
): DialogProperties {
    return DialogProperties(
        dismissOnClickOutside = !stylusOnlyInteractionEnabled,
    )
}
