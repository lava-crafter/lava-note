package com.lavacrafter.notes.ui.design.component

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Hosts a visible overflow button and a long-click surface backed by one [actions] list.
 *
 * Callers provide the normal item action through [onClick]. The context menu itself is identical
 * regardless of whether it was opened from the overflow button or a long click.
 */
@Composable
fun LavaContextActions(
    actions: List<LavaContextAction>,
    modifier: Modifier = Modifier,
    overflowContentDescription: String = "More actions",
    onClick: (() -> Unit)? = null,
    actionSlotWidth: Dp = 48.dp,
    overflowModifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val resolvedActionSlotWidth = if (actions.isNotEmpty()) {
        actionSlotWidth.coerceAtLeast(48.dp)
    } else {
        0.dp
    }

    Box(modifier) {
        val contextModifier = if (onClick != null) {
            Modifier
                .fillMaxSize()
                .padding(end = resolvedActionSlotWidth)
                .lavaFocusIndicator()
                .combinedClickable(
                    onClick = { onClick() },
                    onLongClick = { expanded = true },
                )
        } else {
            Modifier
                .fillMaxSize()
                .padding(end = resolvedActionSlotWidth)
                .pointerInput(actions) {
                    detectTapGestures(onLongPress = { expanded = true })
                }
        }

        Box(modifier = contextModifier) {
            content()
        }

        if (actions.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(resolvedActionSlotWidth)
                    .fillMaxHeight(),
            ) {
                LavaTooltip(
                    text = overflowContentDescription,
                    modifier = Modifier.align(Alignment.Center),
                ) {
                    LavaIconButton(
                        onClick = { expanded = true },
                        contentDescription = overflowContentDescription,
                        modifier = overflowModifier,
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = null,
                        )
                    }
                }
            }
            LavaMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                actions = actions,
            )
        }
    }
}
