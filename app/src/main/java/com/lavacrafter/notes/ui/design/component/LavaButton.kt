// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.ui.design.LavaInteraction

/** The look of a [LavaButton], from most to least emphasis. */
enum class LavaButtonStyle { Filled, Tonal, Outlined, Text }

/**
 * Text button with Lava's press feedback, in the place of Material's `Button`, `FilledTonalButton`,
 * `OutlinedButton` and `TextButton`. New code uses this (and [LavaIconButton] for icons) rather
 * than the Material buttons, so every button reacts to a press the same way and follows the
 * selected shape style.
 *
 * The button is drawn 40dp high and takes touches over at least 48dp. Its text is merged into the
 * button, which has the button role.
 *
 * @param destructive draws a [LavaButtonStyle.Filled] button in the error colours, and the text of
 * the other styles in the error colour.
 */
@Composable
fun LavaButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: LavaButtonStyle = LavaButtonStyle.Filled,
    enabled: Boolean = true,
    destructive: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val accent = if (destructive) colorScheme.error else colorScheme.primary
    val containerColor = when (style) {
        LavaButtonStyle.Filled -> accent
        LavaButtonStyle.Tonal -> colorScheme.secondaryContainer
        LavaButtonStyle.Outlined, LavaButtonStyle.Text -> Color.Transparent
    }
    val contentColor = when (style) {
        LavaButtonStyle.Filled -> if (destructive) colorScheme.onError else colorScheme.onPrimary
        LavaButtonStyle.Tonal -> if (destructive) colorScheme.error else colorScheme.onSecondaryContainer
        LavaButtonStyle.Outlined, LavaButtonStyle.Text -> accent
    }
    val hasContainer = style == LavaButtonStyle.Filled || style == LavaButtonStyle.Tonal
    val disabledOnSurface = colorScheme.onSurface
    val borderColor = when {
        style != LavaButtonStyle.Outlined -> null
        enabled -> colorScheme.outline
        else -> disabledOnSurface.copy(alpha = DISABLED_CONTAINER_ALPHA)
    }
    val horizontalPadding = if (style == LavaButtonStyle.Text) 12.dp else 24.dp

    LavaInteractiveSurface(
        modifier = modifier.minimumInteractiveComponentSize(),
        enabled = enabled,
        onClick = onClick,
        shape = MaterialTheme.shapes.small,
        minWidth = MIN_WIDTH,
        minHeight = HEIGHT,
        containerColor = containerColor,
        contentColor = contentColor,
        contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 8.dp),
        borderColor = borderColor,
        disabledContainerColor = if (hasContainer) {
            disabledOnSurface.copy(alpha = DISABLED_CONTAINER_ALPHA)
        } else {
            Color.Transparent
        },
        disabledContentColor = disabledOnSurface.copy(alpha = LavaInteraction.defaults.disabledContentAlpha),
    ) {
        ProvideTextStyle(MaterialTheme.typography.labelLarge) {
            Row(
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }
}

private val HEIGHT = 40.dp
private val MIN_WIDTH = 58.dp
private const val DISABLED_CONTAINER_ALPHA = 0.12f
