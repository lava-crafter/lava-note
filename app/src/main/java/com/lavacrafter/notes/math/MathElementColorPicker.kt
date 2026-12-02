// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.QuickColorSettingsSnapshot

@Composable
fun MathElementColorPicker(
    colorArgb: Int,
    onColorChange: (Int) -> Unit,
    presets: List<Int> = QuickColorSettingsSnapshot.DefaultPenColors,
) {
    var hexText by remember { mutableStateOf(formatMathColor(colorArgb)) }
    LaunchedEffect(colorArgb) {
        if (parseMathColor(hexText) != colorArgb) hexText = formatMathColor(colorArgb)
    }
    Text(stringResource(R.string.math_element_color), style = MaterialTheme.typography.labelLarge)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        presets.distinct().forEach { preset ->
            Box(
                Modifier
                    .size(32.dp)
                    .background(Color(preset), CircleShape)
                    .border(
                        width = if (preset == colorArgb) 3.dp else 1.dp,
                        color = if (preset == colorArgb) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                        shape = CircleShape,
                    )
                    .clickable { onColorChange(preset or 0xFF000000.toInt()) },
            )
        }
    }
    OutlinedTextField(
        value = hexText,
        onValueChange = { value ->
            hexText = value
            parseMathColor(value)?.let(onColorChange)
        },
        label = { Text(stringResource(R.string.math_custom_color_hex)) },
        keyboardOptions = MathInputKeyboardOptions,
        singleLine = true,
        isError = parseMathColor(hexText) == null,
    )
}

internal fun formatMathColor(colorArgb: Int): String =
    "#%06X".format(colorArgb and 0x00FFFFFF)

internal fun parseMathColor(text: String): Int? {
    val value = text.trim().removePrefix("#")
    if (value.length != 6 || value.any { it.digitToIntOrNull(16) == null }) return null
    return value.toLongOrNull(16)?.toInt()?.or(0xFF000000.toInt())
}
