// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design.component

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.foundation.clickable
import androidx.compose.runtime.Stable
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R

private enum class LavaContextMenuSource {
    OVERFLOW,
    LONG_PRESS,
}

/** Lets what holds the items open the menu of one, for a long press that can also become a drag. */
@Stable
class LavaContextMenuState {
    var open by mutableStateOf(false)
}

/**
 * Hosts a long-click surface and, with [showOverflow], a visible overflow button backed by one
 * [actions] list. Without the button the menu also opens with a right click or the keyboard's menu key.
 *
 * Callers provide the normal item action through [onClick]. The context menu itself is identical
 * regardless of whether it was opened from the overflow button or a long click. With [openOnClick] a
 * click opens it too, in place of [onClick], for an item that has no action of its own. With [menuState]
 * the long press by touch is left to what holds the item; the other ways to open the menu stay.
 */
@Composable
fun LavaContextActions(
    actions: List<LavaContextAction>,
    modifier: Modifier = Modifier,
    overflowContentDescription: String? = null,
    onClick: (() -> Unit)? = null,
    actionSlotWidth: Dp = 48.dp,
    overflowModifier: Modifier = Modifier,
    showOverflow: Boolean = true,
    openOnClick: Boolean = false,
    menuHeader: LavaMenuHeader? = null,
    menuState: LavaContextMenuState? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    var menuSource by remember { mutableStateOf<LavaContextMenuSource?>(null) }
    fun openMenu() {
        if (menuState != null) menuState.open = true else menuSource = LavaContextMenuSource.LONG_PRESS
    }
    val resolvedOverflowContentDescription = overflowContentDescription
        ?: stringResource(R.string.common_more_actions)
    val hasOverflow = showOverflow && actions.isNotEmpty()
    val resolvedActionSlotWidth = if (hasOverflow) {
        actionSlotWidth.coerceAtLeast(48.dp)
    } else {
        0.dp
    }
    Row(modifier) {
        val contextWidthModifier = if (hasOverflow) {
            Modifier.weight(1f)
        } else {
            Modifier.fillMaxWidth()
        }
        val contextModifier = if (onClick != null) {
            contextWidthModifier
                .fillMaxHeight()
                .lavaFocusIndicator()
                .then(
                    if (actions.isEmpty()) Modifier
                    else Modifier.opensContextMenu { openMenu() },
                )
                .then(
                    if (menuState != null) {
                        Modifier
                            .semantics { if (actions.isNotEmpty()) onLongClick(resolvedOverflowContentDescription) { openMenu(); true } }
                            .clickable { if (openOnClick && actions.isNotEmpty()) openMenu() else onClick() }
                    } else {
                        Modifier.combinedClickable(
                            onClick = { if (openOnClick && actions.isNotEmpty()) openMenu() else onClick() },
                            onLongClickLabel = resolvedOverflowContentDescription.takeIf { actions.isNotEmpty() },
                            onLongClick = { openMenu() }.takeIf { actions.isNotEmpty() },
                        )
                    },
                )
        } else {
            contextWidthModifier
                .fillMaxHeight()
                .pointerInput(actions) {
                    detectTapGestures(onLongPress = { menuSource = LavaContextMenuSource.LONG_PRESS })
                }
        }

        Box(modifier = contextModifier) {
            content()
            if (actions.isNotEmpty()) {
                LavaMenu(
                    expanded = menuSource == LavaContextMenuSource.LONG_PRESS || menuState?.open == true,
                    onDismissRequest = {
                        menuSource = null
                        menuState?.open = false
                    },
                    actions = actions,
                    modifier = Modifier.testTag("lava-context-menu-long-press"),
                    header = menuHeader,
                )
            }
        }

        if (hasOverflow) {
            Box(
                modifier = Modifier
                    .width(resolvedActionSlotWidth)
                    .fillMaxHeight(),
            ) {
                LavaTooltip(
                    text = resolvedOverflowContentDescription,
                    modifier = Modifier.align(Alignment.Center),
                ) {
                    LavaIconButton(
                        onClick = { menuSource = LavaContextMenuSource.OVERFLOW },
                        contentDescription = resolvedOverflowContentDescription,
                        modifier = overflowModifier,
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = null,
                        )
                    }
                }
                LavaMenu(
                    expanded = menuSource == LavaContextMenuSource.OVERFLOW,
                    onDismissRequest = { menuSource = null },
                    actions = actions,
                    modifier = Modifier.testTag("lava-context-menu-overflow"),
                    header = menuHeader,
                )
            }
        }
    }
}

/** The mouse and keyboard counterparts of a long press. */
internal fun Modifier.opensContextMenu(open: () -> Unit): Modifier = this
    .onKeyEvent { event ->
        (event.key == Key.Menu && event.type == KeyEventType.KeyUp).also { if (it) open() }
    }
    .pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                    event.changes.forEach { it.consume() }
                    open()
                }
            }
        }
    }
