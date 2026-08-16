package com.lavacrafter.notes.ui.design.component

import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties

/**
 * Action model shared by visible overflow and long-click context entry points.
 *
 * Destructive actions automatically require confirmation when rendered by [LavaMenu].
 */
data class LavaContextAction(
    val id: String,
    val label: String,
    val onClick: () -> Unit,
    val enabled: Boolean = true,
    val contentDescription: String = label,
    val destructive: Boolean = false,
    val requiresConfirmation: Boolean = destructive,
    val confirmationTitle: String = "Confirm action",
    val confirmationMessage: String? = null,
    val confirmationConfirmLabel: String = label,
    val leadingIcon: (@Composable () -> Unit)? = null,
    val modifier: Modifier = Modifier,
)

/** A labeled group of related actions in an overflow menu. */
data class LavaMenuSection(
    val label: String,
    val actions: List<LavaContextAction>,
)

/** Shared menu facade for context and overflow actions. */
@Composable
fun LavaMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    actions: List<LavaContextAction> = emptyList(),
    sections: List<LavaMenuSection> = emptyList(),
    modifier: Modifier = Modifier,
) {
    var pendingConfirmation by remember { mutableStateOf<LavaContextAction?>(null) }
    val resolvedSections = if (sections.isNotEmpty()) {
        sections.filter { it.actions.isNotEmpty() }
    } else {
        listOf(LavaMenuSection(label = "", actions = actions))
    }

    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier.clip(MaterialTheme.shapes.medium),
        properties = PopupProperties(focusable = true),
    ) {
        resolvedSections.forEachIndexed { index, section ->
            if (index > 0) {
                HorizontalDivider()
            }
            if (section.label.isNotBlank()) {
                Text(
                    text = section.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .semantics { contentDescription = section.label },
                )
            }
            section.actions.forEach { action ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = action.label,
                            color = if (action.destructive) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        )
                    },
                    onClick = {
                        onDismissRequest()
                        if (action.requiresConfirmation) {
                            pendingConfirmation = action
                        } else {
                            action.onClick()
                        }
                    },
                    enabled = action.enabled,
                    leadingIcon = action.leadingIcon,
                    modifier = action.modifier.semantics { contentDescription = action.contentDescription },
                )
            }
        }
    }

    pendingConfirmation?.let { action ->
        LavaDialog(
            title = action.confirmationTitle,
            text = action.confirmationMessage
                ?: "Are you sure you want to ${action.label.lowercase()}?",
            confirmLabel = action.confirmationConfirmLabel,
            destructive = action.destructive,
            onDismissRequest = { pendingConfirmation = null },
            onConfirm = {
                pendingConfirmation = null
                action.onClick()
            },
        )
    }
}
