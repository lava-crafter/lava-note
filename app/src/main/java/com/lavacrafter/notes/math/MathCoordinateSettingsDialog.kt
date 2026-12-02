// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.math.MathCalculation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.math.abs

/** A typed step's state while the plugin reads it. */
internal sealed interface MathStepInput {
    data object Automatic : MathStepInput
    data object Pending : MathStepInput
    data object Invalid : MathStepInput
    data object Unavailable : MathStepInput
    data class Ready(val step: MathStep) : MathStepInput
}

/**
 * P7-B2: the math page's coordinate system (workspace top bar → Coordinates). Rectangular pages take
 * x and y steps, polar pages a radius and an angle step; an empty step is automatic. Steps are math
 * input read by the plugin ([evaluate]); the zoom presets that the Axes menu offered are here too.
 */
@Composable
internal fun MathCoordinateSettingsDialog(
    initial: MathCoordinateSettings?,
    scale: Float,
    onScale: (Float) -> Unit,
    evaluate: suspend (String) -> MathCalculation,
    onApply: (MathCoordinateSettings?) -> Unit,
    onDismiss: () -> Unit,
) {
    val start = initial ?: MathCoordinateSettings.Default
    var polar by remember { mutableStateOf(start.polar) }
    var xText by remember { mutableStateOf(start.xStep?.raw.orEmpty()) }
    var yText by remember { mutableStateOf(start.yStep?.raw.orEmpty()) }
    var angleText by remember { mutableStateOf(start.angleStep?.raw.orEmpty()) }
    val x = rememberStepInput(xText, start.xStep, evaluate)
    val y = rememberStepInput(yText, start.yStep, evaluate)
    val angle = rememberStepInput(angleText, start.angleStep, evaluate)
    val used = if (polar) listOf(x, angle) else listOf(x, y)
    val ready = used.none { it is MathStepInput.Pending || it is MathStepInput.Invalid || it is MathStepInput.Unavailable }
    var zoomExpanded by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("math_coordinate_settings"),
        title = { Text(stringResource(R.string.math_coordinates_title)) },
        text = { com.lavacrafter.notes.math.input.MathKeypadHost {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !polar, onClick = { polar = false }, label = { Text(stringResource(R.string.math_coordinates_rectangular)) })
                    FilterChip(selected = polar, onClick = { polar = true }, label = { Text(stringResource(R.string.math_coordinates_polar)) })
                }
                StepField(stringResource(if (polar) R.string.math_coordinates_radius_step else R.string.math_coordinates_x_step), xText, x) { xText = it }
                if (polar) StepField(stringResource(R.string.math_coordinates_angle_step), angleText, angle) { angleText = it }
                else StepField(stringResource(R.string.math_coordinates_y_step), yText, y) { yText = it }
                Box {
                    OutlinedButton(onClick = { zoomExpanded = true }) {
                        Text(stringResource(R.string.math_coordinates_zoom) + " " +
                            (mathAxisScaleOptions.firstOrNull { abs(it.second - scale) <= .01f }?.first ?: "%.1fx".format(scale)))
                    }
                    DropdownMenu(expanded = zoomExpanded, onDismissRequest = { zoomExpanded = false }) {
                        mathAxisScaleOptions.forEach { (label, preset) ->
                            DropdownMenuItem(text = { Text(if (abs(preset - scale) <= .01f) "✓ $label" else label) },
                                onClick = { onScale(preset); zoomExpanded = false })
                        }
                    }
                }
            }
        } },
        confirmButton = {
            TextButton(enabled = ready, onClick = {
                fun MathStepInput.step() = (this as? MathStepInput.Ready)?.step
                onApply(MathCoordinateSettings(polar, x.step(), if (polar) start.yStep.takeIf { yText == it?.raw } else y.step(),
                    if (polar) angle.step() else start.angleStep.takeIf { angleText == it?.raw }).takeIf { it != MathCoordinateSettings.Default })
            }) { Text(stringResource(R.string.math_coordinates_apply)) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { onApply(null) }) { Text(stringResource(R.string.math_coordinates_reset)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.math_cancel)) }
            }
        },
    )
}

@Composable
private fun rememberStepInput(text: String, saved: MathStep?, evaluate: suspend (String) -> MathCalculation): MathStepInput {
    var state by remember { mutableStateOf<MathStepInput>(if (saved != null) MathStepInput.Ready(saved) else MathStepInput.Automatic) }
    LaunchedEffect(text) {
        val raw = text.trim()
        if (raw.isEmpty()) { state = MathStepInput.Automatic; return@LaunchedEffect }
        if (saved != null && raw == saved.raw) { state = MathStepInput.Ready(saved); return@LaunchedEffect }
        state = MathStepInput.Pending
        delay(250)
        state = try {
            MathStep.from(raw, evaluate(raw))?.let { MathStepInput.Ready(it) } ?: MathStepInput.Invalid
        } catch (cancel: CancellationException) { throw cancel
        } catch (_: Exception) { MathStepInput.Unavailable }
    }
    return state
}

@Composable
private fun StepField(label: String, text: String, input: MathStepInput, onChange: (String) -> Unit) {
    Column {
        com.lavacrafter.notes.math.input.MathTextField(value = text, onValueChange = onChange, label = { Text(label) }, singleLine = true,
            placeholder = { Text(stringResource(R.string.math_coordinates_automatic)) }, modifier = Modifier.fillMaxWidth())
        val status = when (input) {
            MathStepInput.Automatic -> stringResource(R.string.math_coordinates_automatic)
            MathStepInput.Pending -> stringResource(R.string.math_coordinates_pending)
            MathStepInput.Invalid -> stringResource(R.string.math_coordinates_invalid)
            MathStepInput.Unavailable -> stringResource(R.string.math_coordinates_unavailable)
            is MathStepInput.Ready -> stringResource(R.string.math_coordinates_value, input.step.label(1))
        }
        Text(status, style = MaterialTheme.typography.bodySmall,
            color = if (input is MathStepInput.Invalid || input is MathStepInput.Unavailable) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
