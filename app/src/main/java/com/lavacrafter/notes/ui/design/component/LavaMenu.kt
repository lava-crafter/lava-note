// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design.component

import android.annotation.SuppressLint
import android.view.MotionEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuAnchorPosition
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.lavacrafter.notes.R

data class LavaActionConfirmation(
    val title: String,
    val message: String,
    val confirmLabel: String,
)

/**
 * Action model shared by visible overflow and long-click context entry points.
 *
 * Destructive styling is independent from the optional confirmation policy.
 */
data class LavaContextAction(
    val id: String,
    val label: String,
    val onClick: () -> Unit,
    val enabled: Boolean = true,
    val contentDescription: String = label,
    val destructive: Boolean = false,
    val confirmation: LavaActionConfirmation? = null,
    val leadingIcon: (@Composable () -> Unit)? = null,
    val modifier: Modifier = Modifier,
    val selectable: Boolean = false,
    val selected: Boolean = false,
    val children: List<LavaContextAction> = emptyList(),
)

/** A labeled group of related actions in an overflow menu. */
data class LavaMenuSection(
    val label: String,
    val actions: List<LavaContextAction>,
)

/** Says at the top of a menu what it acts on. */
data class LavaMenuHeader(val title: String, val icon: (@Composable () -> Unit)? = null)

/** Shared menu facade for context and overflow actions. */
val LavaMenuItemIdKey = SemanticsPropertyKey<String>("LavaMenuItemId")
val LavaSubmenuIdKey = SemanticsPropertyKey<String>("LavaSubmenuId")

@Composable
fun LavaMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    actions: List<LavaContextAction> = emptyList(),
    sections: List<LavaMenuSection> = emptyList(),
    modifier: Modifier = Modifier,
    /** With a header the destructive actions of [actions] also stand apart from the others. */
    header: LavaMenuHeader? = null,
) {
    var pendingConfirmation by remember { mutableStateOf<LavaContextAction?>(null) }
    var openSubmenuId by remember { mutableStateOf<String?>(null) }
    val resolvedSections = if (sections.isNotEmpty()) {
        sections.filter { it.actions.isNotEmpty() }
    } else if (header != null) {
        actions.partition { !it.destructive }.toList().filter { it.isNotEmpty() }.map { LavaMenuSection(label = "", actions = it) }
    } else {
        listOf(LavaMenuSection(label = "", actions = actions))
    }

    LaunchedEffect(expanded) {
        if (!expanded) openSubmenuId = null
    }

    fun dismissHierarchy() {
        openSubmenuId = null
        onDismissRequest()
    }

    fun selectAction(action: LavaContextAction) {
        dismissHierarchy()
        if (action.confirmation != null) {
            pendingConfirmation = action
        } else {
            action.onClick()
        }
    }

    val ungrouped = resolvedSections.size == 1 && resolvedSections.single().label.isBlank()

    RecordMenuAnchor(expanded)
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = ::dismissHierarchy,
        modifier = modifier,
        properties = MenuDefaults.DefaultMenuProperties,
        // Plain rows are transparent while selectable rows paint the group color, so without a
        // group behind them the menu itself must have that color for the rows to match.
        containerColor = if (ungrouped) MenuDefaults.groupStandardContainerColor else MenuDefaults.containerColor,
    ) {
        header?.let { MenuHeader(it) }
        if (ungrouped) {
            val section = resolvedSections.single()
            section.actions.forEachIndexed { actionIndex, action ->
                LavaMenuActionItem(
                    action = action,
                    itemIndex = actionIndex,
                    itemCount = section.actions.size,
                    expanded = openSubmenuId == action.id,
                    onOpenSubmenu = { openSubmenuId = action.id },
                    onCloseSubmenu = { openSubmenuId = null },
                    onSelectAction = ::selectAction,
                    onDismissHierarchy = ::dismissHierarchy,
                )
            }
        } else {
            resolvedSections.forEachIndexed { index, section ->
                DropdownMenuGroup(
                    shapes = MenuDefaults.groupShape(index, resolvedSections.size),
                ) {
                    if (section.label.isNotBlank()) {
                        MenuDefaults.DropdownMenuGroupLabel {
                            Text(
                                text = section.label,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.semantics { contentDescription = section.label },
                            )
                        }
                    }
                    section.actions.forEachIndexed { actionIndex, action ->
                        LavaMenuActionItem(
                            action = action,
                            itemIndex = actionIndex,
                            itemCount = section.actions.size,
                            expanded = openSubmenuId == action.id,
                            onOpenSubmenu = { openSubmenuId = action.id },
                            onCloseSubmenu = { openSubmenuId = null },
                            onSelectAction = ::selectAction,
                            onDismissHierarchy = ::dismissHierarchy,
                        )
                    }
                }
            }
        }
    }

    pendingConfirmation?.let { action ->
        action.confirmation?.let { confirmation ->
            LavaDialog(
                title = confirmation.title,
                text = confirmation.message,
                confirmLabel = confirmation.confirmLabel,
                dismissLabel = stringResource(R.string.common_cancel),
                destructive = action.destructive,
                onDismissRequest = { pendingConfirmation = null },
                onConfirm = {
                    pendingConfirmation?.let { pendingAction ->
                        pendingConfirmation = null
                        pendingAction.onClick()
                    }
                },
            )
        }
    }
}

@Composable
private fun MenuHeader(header: LavaMenuHeader) {
    Row(
        // The width of the longest action, not of a long name.
        modifier = Modifier.widthIn(max = 280.dp).padding(horizontal = 16.dp, vertical = 10.dp).testTag("lava-menu-header"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        header.icon?.invoke()
        Text(
            header.title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun LavaMenuActionItem(
    action: LavaContextAction,
    itemIndex: Int,
    itemCount: Int,
    expanded: Boolean,
    onOpenSubmenu: () -> Unit,
    onCloseSubmenu: () -> Unit,
    onSelectAction: (LavaContextAction) -> Unit,
    onDismissHierarchy: () -> Unit,
) {
    val submenuStateDescription = if (expanded) {
        stringResource(R.string.lava_menu_submenu_expanded)
    } else {
        stringResource(R.string.lava_menu_submenu_collapsed)
    }

    Box {
        if (action.selectable && action.children.isEmpty()) {
            SelectableLavaMenuItem(
                action = action,
                itemIndex = itemIndex,
                itemCount = itemCount,
                onSelectAction = onSelectAction,
            )
        } else {
            DropdownMenuItem(
                onClick = {
                    if (action.children.isNotEmpty()) onOpenSubmenu() else onSelectAction(action)
                },
                text = {
                    Text(
                        text = action.label,
                        color = if (action.destructive) {
                            MaterialTheme.colorScheme.error
                        } else {
                            Color.Unspecified
                        },
                    )
                },
                shape = MenuDefaults.itemShape(itemIndex, itemCount).shape,
                modifier = Modifier
                    .testTag("lava-menu-item:${action.id}")
                    .then(action.modifier)
                    .semantics(mergeDescendants = true) {
                        this[LavaMenuItemIdKey] = "lava-menu-item:${action.id}"
                        contentDescription = action.contentDescription
                        role = Role.Button
                        if (action.children.isNotEmpty()) {
                            this[LavaSubmenuIdKey] = "lava-submenu:${action.id}"
                            stateDescription = submenuStateDescription
                        }
                    },
                leadingIcon = action.leadingIcon,
                trailingContent = if (action.children.isNotEmpty()) {
                    {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                        )
                    }
                } else {
                    null
                },
                enabled = action.enabled,
            )
        }

        if (expanded) {
            // The popup reports Back and outside taps through the same callback, and a BackHandler
            // never sees its Back. OutsideTapEffect takes the taps, which leaves Back here.
            DropdownMenuPopup(
                expanded = true,
                onDismissRequest = onCloseSubmenu,
                popupPositionProvider = MenuDefaults.rememberDropdownMenuPopupPositionProvider(
                    MenuAnchorPosition.Right,
                ),
                properties = MenuDefaults.DefaultMenuProperties,
            ) {
                OutsideTapEffect(onDismissHierarchy)
                DropdownMenuGroup(shapes = MenuDefaults.groupShape(0, 1)) {
                    action.children.forEachIndexed { childIndex, child ->
                        LavaMenuChildItem(
                            action = child,
                            itemIndex = childIndex,
                            itemCount = action.children.size,
                            onSelectAction = onSelectAction,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Handles taps outside the popup window hosting this composable in place of the popup.
 *
 * The popup itself would dismiss on touch down, which is also how a back swipe from the screen edge
 * starts. Waiting for the finger to lift tells them apart: the system cancels the touch of a swipe.
 */
@SuppressLint("ClickableViewAccessibility") // There is no view to click outside the window.
@Composable
private fun OutsideTapEffect(onOutsideTap: () -> Unit) {
    val window = LocalView.current.rootView
    val currentOnOutsideTap by rememberUpdatedState(onOutsideTap)
    DisposableEffect(window) {
        var tracking = false
        window.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    tracking = event.x < 0 || event.x >= view.width || event.y < 0 || event.y >= view.height
                    tracking
                }
                MotionEvent.ACTION_OUTSIDE -> {
                    currentOnOutsideTap()
                    true
                }
                else -> {
                    val handled = tracking
                    if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                        tracking = false
                        if (handled && event.actionMasked == MotionEvent.ACTION_UP) currentOnOutsideTap()
                    }
                    handled
                }
            }
        }
        onDispose { window.setOnTouchListener(null) }
    }
}

@Composable
private fun SelectableLavaMenuItem(
    action: LavaContextAction,
    itemIndex: Int,
    itemCount: Int,
    onSelectAction: (LavaContextAction) -> Unit,
) {
    SelectableDropdownMenuItem(
        selected = action.selected,
        onClick = { onSelectAction(action) },
        text = {
            Text(
                text = action.label,
                color = if (action.destructive) {
                    MaterialTheme.colorScheme.error
                } else {
                    Color.Unspecified
                },
            )
        },
        shapes = MenuDefaults.itemShape(itemIndex, itemCount),
        modifier = Modifier
            .testTag("lava-menu-item:${action.id}")
            .then(action.modifier)
            .semantics(mergeDescendants = true) {
                this[LavaMenuItemIdKey] = "lava-menu-item:${action.id}"
                contentDescription = action.contentDescription
                role = Role.RadioButton
                selected = action.selected
            },
        leadingIcon = action.leadingIcon,
        enabled = action.enabled,
    )
}

@Composable
private fun LavaMenuChildItem(
    action: LavaContextAction,
    itemIndex: Int,
    itemCount: Int,
    onSelectAction: (LavaContextAction) -> Unit,
) {
    if (action.selectable) {
        SelectableLavaMenuItem(action, itemIndex, itemCount, onSelectAction)
        return
    }
    DropdownMenuItem(
        onClick = { onSelectAction(action) },
        text = {
            Text(
                text = action.label,
                color = if (action.destructive) {
                    MaterialTheme.colorScheme.error
                } else {
                    Color.Unspecified
                },
            )
        },
        shape = MenuDefaults.itemShape(itemIndex, itemCount).shape,
        modifier = Modifier
            .testTag("lava-menu-item:${action.id}")
            .then(action.modifier)
            .semantics(mergeDescendants = true) {
                this[LavaMenuItemIdKey] = "lava-menu-item:${action.id}"
                contentDescription = action.contentDescription
                role = Role.Button
            },
        leadingIcon = action.leadingIcon,
        enabled = action.enabled,
    )
}
