// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.floor

/**
 * A slider between a − and a + button, with its value written in the thumb and [ticks] equal steps
 * marked on the track. Dragging is continuous; the buttons move to the next mark.
 */
@Composable
internal fun StepSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueLabel: String,
    description: String,
    decreaseDescription: String,
    increaseDescription: String,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    ticks: Int = STEP_SLIDER_TICKS,
) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onValueChange(steppedSliderValue(value, valueRange, ticks, -1)) }) {
            Icon(Icons.Default.Remove, contentDescription = decreaseDescription)
        }
        val state = remember(valueRange) { SliderState(value, 0, valueRange) }
        if (state.value != value) state.value = value
        Slider(
            state = state,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f).semantics { contentDescription = description },
            thumb = {
                Surface(shape = CircleShape, color = colors.primary, contentColor = colors.onPrimary) {
                    Box(Modifier.sizeIn(minWidth = 32.dp, minHeight = 32.dp), contentAlignment = Alignment.Center) {
                        Text(valueLabel, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp))
                    }
                }
            },
            track = { state ->
                val fraction = ((state.value - valueRange.start) / (valueRange.endInclusive - valueRange.start)).coerceIn(0f, 1f)
                SliderDefaults.Track(
                    sliderState = state,
                    drawStopIndicator = null,
                    thumbTrackGapSize = 0.dp,
                    modifier = Modifier.drawWithContent {
                        drawContent()
                        val radius = 1.5.dp.toPx()
                        val inset = size.height / 2f
                        val span = size.width - 2f * inset
                        for (index in 0..ticks) {
                            val position = index.toFloat() / ticks
                            val color = if (position <= fraction) colors.onPrimary else colors.onSurfaceVariant
                            drawCircle(color.copy(alpha = 0.6f), radius, Offset(inset + span * position, size.height / 2f))
                        }
                    },
                )
            },
        )
        IconButton(onClick = { onValueChange(steppedSliderValue(value, valueRange, ticks, 1)) }) {
            Icon(Icons.Default.Add, contentDescription = increaseDescription)
        }
    }
}

internal const val STEP_SLIDER_TICKS = 10

/** The next mark from [value] in [direction] (+1 or −1), where [ticks] equal steps divide [range]. */
internal fun steppedSliderValue(value: Float, range: ClosedFloatingPointRange<Float>, ticks: Int, direction: Int): Float {
    val length = range.endInclusive - range.start
    if (length <= 0f || ticks <= 0) return value
    val position = (value - range.start) / length * ticks
    val epsilon = 1e-3f
    val next = if (direction > 0) floor(position + epsilon) + 1f else ceil(position - epsilon) - 1f
    return range.start + next.coerceIn(0f, ticks.toFloat()) / ticks * length
}
