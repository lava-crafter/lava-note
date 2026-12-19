// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.canvas.tools.formatRgbHex

/** The fixed pen inks on the first level of the pen panel. */
internal val PenPaletteColors: List<Color> = listOf(
    Color(0xFF000000),
    Color(0xFF5F6368),
    Color(0xFF0D2B6B),
    Color(0xFF1A5FD0),
    Color(0xFFD32F2F),
    Color(0xFFEF6C00),
    Color(0xFF2E7D32),
    Color(0xFF7B1FA2),
)

/** The fixed highlighter inks: light colours that leave printed text readable. */
internal val HighlighterPaletteColors: List<Color> = listOf(
    Color(0xFFFFEB3B),
    Color(0xFFFFB74D),
    Color(0xFFF48FB1),
    Color(0xFFEF5350),
    Color(0xFFAED581),
    Color(0xFF4FC3F7),
    Color(0xFFB39DDB),
    Color(0xFFBDBDBD),
)

/** Index of [current] in [palette], ignoring alpha, or -1 when it is a custom colour. */
internal fun paletteIndexOf(palette: List<Color>, current: Color): Int {
    val argb = current.copy(alpha = 1f).toArgb()
    return palette.indexOfFirst { it.toArgb() == argb }
}

/**
 * One row of fixed inks ending with the custom-colour swatch. When [current] is not one of the
 * fixed inks, the custom swatch shows it inside the colour ring and is the selected one.
 */
@Composable
internal fun InkPalette(
    palette: List<Color>,
    current: Color,
    onPick: (Color) -> Unit,
    onCustom: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectedIndex = paletteIndexOf(palette, current)
    val darkPanel = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        palette.forEachIndexed { index, color ->
            val hex = formatRgbHex(color)
            InkSwatch(
                selected = index == selectedIndex,
                onClick = { onPick(color) },
                description = hex,
                checkColor = checkColorOn(color),
                modifier = Modifier.testTag("ink-palette-color:${hex.removePrefix("#")}"),
            ) {
                drawCircle(color, radius = SWATCH_RADIUS.toPx())
                // Light inks need an edge on a white panel, dark inks on a dark one.
                drawCircle(swatchEdge(color, darkPanel), radius = SWATCH_RADIUS.toPx(), style = Stroke(1.dp.toPx()))
            }
        }
        val custom = if (selectedIndex < 0) current.copy(alpha = 1f) else null
        InkSwatch(
            selected = custom != null,
            onClick = onCustom,
            description = stringResource(R.string.canvas_custom_color),
            checkColor = custom?.let(::checkColorOn) ?: Color.Unspecified,
            modifier = Modifier.testTag("ink-palette-custom"),
        ) {
            val radius = SWATCH_RADIUS.toPx()
            if (custom == null) {
                drawCircle(Brush.sweepGradient(RAINBOW, center), radius)
                drawCircle(
                    Brush.radialGradient(listOf(Color.White, Color.White.copy(alpha = 0f)), center, radius),
                    radius,
                )
            } else {
                val ring = 3.dp.toPx()
                drawCircle(Brush.sweepGradient(RAINBOW, center), radius - ring / 2f, style = Stroke(ring))
                drawCircle(custom, radius - ring - 1.dp.toPx())
            }
        }
    }
}

@Composable
private fun InkSwatch(
    selected: Boolean,
    onClick: () -> Unit,
    description: String,
    checkColor: Color,
    modifier: Modifier = Modifier,
    draw: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .size(SWATCH_SLOT)
            .clip(CircleShape)
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(SWATCH_SLOT)) { draw() }
        if (selected) {
            Icon(Icons.Default.Check, contentDescription = null, tint = checkColor, modifier = Modifier.size(18.dp))
        }
    }
}

private fun swatchEdge(color: Color, darkPanel: Boolean): Color = when {
    darkPanel && color.luminance() < 0.1f -> Color.White.copy(alpha = 0.3f)
    darkPanel -> Color.Transparent
    color.luminance() > 0.7f -> Color.Black.copy(alpha = 0.22f)
    else -> Color.Black.copy(alpha = 0.1f)
}

private fun checkColorOn(color: Color): Color =
    if (color.copy(alpha = 1f).luminance() > 0.45f) Color.Black else Color.White

private val SWATCH_SLOT = 36.dp
private val SWATCH_RADIUS = 14.dp
private val RAINBOW = listOf(
    Color(0xFFFF3B30),
    Color(0xFFFF9500),
    Color(0xFFFFEB3B),
    Color(0xFF34C759),
    Color(0xFF00BCD4),
    Color(0xFF3F51B5),
    Color(0xFFAF52DE),
    Color(0xFFFF3B30),
)
