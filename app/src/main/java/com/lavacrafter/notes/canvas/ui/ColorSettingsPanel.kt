// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import android.graphics.Color as AndroidColor
import android.view.MotionEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.canvas.tools.BrushPresetId
import com.lavacrafter.notes.canvas.tools.colorBrightness
import com.lavacrafter.notes.canvas.tools.formatRgbHex
import com.lavacrafter.notes.canvas.tools.parseRgbHex
import com.lavacrafter.notes.data.QuickColorFamily
import com.lavacrafter.notes.ui.design.LavaSpacing
import kotlin.math.atan2
import kotlin.math.sqrt

internal sealed interface ColorEditTarget {
    data class Brush(val presetId: BrushPresetId) : ColorEditTarget
    data class QuickColor(val family: QuickColorFamily, val index: Int) : ColorEditTarget
}

@Composable
internal fun ColorSettingsPanel(
    target: ColorEditTarget,
    color: Color,
    onColorChange: (Color) -> Unit,
    onBack: (() -> Unit)?,
    onClose: () -> Unit,
) {
    var hexText by remember(target) { mutableStateOf(formatRgbHex(color)) }
    var hueSaturation by remember(target) { mutableStateOf(color.hueSaturation()) }
    var brightness by remember(target) { mutableStateOf(colorBrightness(color)) }
    val heading = when (target) {
        is ColorEditTarget.Brush -> stringResource(R.string.canvas_current_brush)
        is ColorEditTarget.QuickColor -> stringResource(R.string.canvas_quick_color_number, target.index + 1)
    }

    val availableScreenHeight = (LocalConfiguration.current.screenHeightDp.dp - 32.dp).coerceAtLeast(200.dp)
    Column(
        modifier = Modifier
            .widthIn(min = 280.dp, max = 460.dp)
            .heightIn(max = availableScreenHeight)
            .verticalScroll(rememberScrollState())
            .padding(LavaSpacing.large),
        verticalArrangement = Arrangement.spacedBy(LavaSpacing.medium),
    ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.canvas_back))
                    }
                }
                Text(stringResource(R.string.canvas_color), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.canvas_close))
                }
            }
            HorizontalDivider()
            Text(heading, style = MaterialTheme.typography.labelLarge)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LavaSpacing.medium)) {
                Box(Modifier.size(40.dp).background(color, CircleShape))
                OutlinedTextField(
                    value = hexText,
                    onValueChange = { input ->
                        hexText = input
                        parseRgbHex(input)?.let { parsed ->
                            hueSaturation = parsed.hueSaturation()
                            brightness = colorBrightness(parsed)
                            onColorChange(parsed)
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .onFocusChanged { focus ->
                            if (!focus.isFocused) parseRgbHex(hexText)?.let { hexText = formatRgbHex(it) }
                        },
                    singleLine = true,
                    isError = hexText.isNotEmpty() && parseRgbHex(hexText) == null,
                    label = { Text(stringResource(R.string.canvas_hex)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = { parseRgbHex(hexText)?.let { hexText = formatRgbHex(it) } },
                    ),
                )
            }
            Text(stringResource(R.string.canvas_color_wheel), style = MaterialTheme.typography.labelLarge)
            HueSaturationWheel(
                hue = hueSaturation.first,
                saturation = hueSaturation.second,
                onPick = { hue, saturation ->
                    hueSaturation = hue to saturation
                    val changed = colorForHsv(hue, saturation, brightness)
                    hexText = formatRgbHex(changed)
                    onColorChange(changed)
                },
            )
            Text(
                stringResource(R.string.canvas_brightness_value, (brightness * 100).toInt()),
                style = MaterialTheme.typography.labelLarge,
            )
            Slider(
                value = brightness,
                onValueChange = { next ->
                    brightness = next
                    val changed = colorForHsv(hueSaturation.first, hueSaturation.second, next)
                    hexText = formatRgbHex(changed)
                    onColorChange(changed.copy(alpha = 1f))
                },
            )
    }
}

@Composable
private fun HueSaturationWheel(hue: Float, saturation: Float, onPick: (Float, Float) -> Unit) {
    val density = LocalDensity.current
    val wheelDescription = stringResource(R.string.canvas_color_wheel)
    val radius = 96.dp
    val radiusPx = with(density) { radius.toPx() }
    val bitmap = remember(radiusPx) { createColorWheelBitmap((radiusPx * 2).toInt()) }
    Box(
        modifier = Modifier
            .size(radius * 2)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape)
            .semantics { contentDescription = wheelDescription }
            .pointerInteropFilter { event ->
                if (event.action == MotionEvent.ACTION_DOWN || event.action == MotionEvent.ACTION_MOVE) {
                    val dx = event.x - radiusPx
                    val dy = event.y - radiusPx
                    val distance = sqrt(dx * dx + dy * dy)
                    if (distance <= radiusPx) {
                        onPick(((atan2(dy, dx) * 180f / Math.PI.toFloat()) + 360f) % 360f, distance / radiusPx)
                    }
                    true
                } else false
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(radius * 2)) { drawImage(bitmap.asImageBitmap()) }
        val indicatorX = kotlin.math.cos(Math.toRadians(hue.toDouble())).toFloat() * saturation * radiusPx
        val indicatorY = kotlin.math.sin(Math.toRadians(hue.toDouble())).toFloat() * saturation * radiusPx
        Canvas(Modifier.size(radius * 2)) {
            drawCircle(Color.White, radius = 8.dp.toPx(), center = center + androidx.compose.ui.geometry.Offset(indicatorX, indicatorY), style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
        }
    }
}

private fun createColorWheelBitmap(diameter: Int): android.graphics.Bitmap {
    val bitmap = android.graphics.Bitmap.createBitmap(diameter, diameter, android.graphics.Bitmap.Config.ARGB_8888)
    val pixels = IntArray(diameter * diameter)
    val radius = diameter / 2f
    for (y in 0 until diameter) for (x in 0 until diameter) {
        val dx = x - radius
        val dy = y - radius
        val distance = sqrt(dx * dx + dy * dy)
        pixels[y * diameter + x] = if (distance <= radius) {
            AndroidColor.HSVToColor(floatArrayOf(((atan2(dy, dx) * 180f / Math.PI.toFloat()) + 360f) % 360f, distance / radius, 1f))
        } else AndroidColor.TRANSPARENT
    }
    bitmap.setPixels(pixels, 0, diameter, 0, 0, diameter, diameter)
    return bitmap
}

private fun Color.hueSaturation(): Pair<Float, Float> {
    val hsv = FloatArray(3)
    AndroidColor.colorToHSV(toArgb(), hsv)
    return hsv[0] to hsv[1]
}

private fun colorForHsv(hue: Float, saturation: Float, brightness: Float): Color =
    Color(AndroidColor.HSVToColor(floatArrayOf(hue, saturation, brightness)))
