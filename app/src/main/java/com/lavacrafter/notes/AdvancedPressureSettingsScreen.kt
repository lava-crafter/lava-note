// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.view.MotionEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ComposeUiFlags
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.motionEventSpy
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.ImeAction
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lavacrafter.notes.canvas.tools.formatBrushSize
import com.lavacrafter.notes.data.AdvancedPressureSettings
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun AdvancedPressureSettingsScreen(
    settings: AdvancedPressureSettings,
    color: Color,
    onSettingsChange: (AdvancedPressureSettings) -> Unit,
    onNavigateBack: () -> Unit,
    penName: String = "",
    onDeletePen: (() -> Unit)? = null,
    canDeletePen: Boolean = true,
    customPenName: String? = null,
    onNameChange: ((String) -> Unit)? = null,
) {
    var draft by remember { mutableStateOf(settings) }
    var dragging by remember { mutableStateOf(false) }
    var pressure by remember { mutableFloatStateOf(0f) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    LaunchedEffect(settings) { if (!dragging) draft = settings }
    DisposableEffect(Unit) {
        val previous = ComposeUiFlags.isTriggerMoveEventsWhenLocationHasNotChangedEnabled
        // Compose otherwise drops stationary MOVE events, including changes in tip pressure.
        ComposeUiFlags.isTriggerMoveEventsWhenLocationHasNotChangedEnabled = true
        onDispose { ComposeUiFlags.isTriggerMoveEventsWhenLocationHasNotChangedEnabled = previous }
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (!resumed) pressure = 0f
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            pressure = 0f
        }
    }
    val finishDrag = {
        dragging = false
        onSettingsChange(draft)
    }
    val cancelDrag = { dragging = false; draft = settings }
    Scaffold(
        modifier = Modifier.fillMaxSize().testTag("advanced-pressure-root").motionEventSpy { event ->
            if (resumed) stylusTipPressure(event)?.let { pressure = it }
        },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.settings_advanced_pressure), style = MaterialTheme.typography.titleMedium)
                        if (penName.isNotBlank()) Text(penName, style = MaterialTheme.typography.labelLarge)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack, modifier = Modifier.testTag("advanced-pressure-back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back))
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 760.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (onNameChange != null) {
                    var nameDraft by remember { mutableStateOf(customPenName.orEmpty()) }
                    var nameEdited by remember { mutableStateOf(false) }
                    val focusManager = LocalFocusManager.current
                    OutlinedTextField(
                        value = nameDraft,
                        onValueChange = {
                            if (it.codePointCount(0, it.length) <= 10) {
                                nameDraft = it
                                nameEdited = true
                                if (it.isNotBlank()) onNameChange(it)
                            }
                        },
                        label = { Text(stringResource(R.string.canvas_pen_name)) },
                        placeholder = { Text(penName) },
                        supportingText = { Text(stringResource(R.string.canvas_pen_name_length)) },
                        isError = nameEdited && nameDraft.isBlank(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        modifier = Modifier.fillMaxWidth().testTag("pen-preset-name"),
                    )
                }
                Text(stringResource(R.string.settings_pressure_instruction))
                Text(
                    stringResource(R.string.settings_pressure_current, (pressure * 100).roundToInt()),
                    modifier = Modifier.testTag("pressure-live-indicator").semantics {
                        progressBarRangeInfo = ProgressBarRangeInfo(pressure, 0f..1f)
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
                EndpointRangeBar(
                    minValue = draft.minPressure, maxValue = draft.maxPressure, range = 0f..1f,
                    minAllowed = 0f..(draft.maxPressure - 0.01f), maxAllowed = (draft.minPressure + 0.01f)..1f,
                    minLabel = stringResource(R.string.settings_pressure_min, (draft.minPressure * 100).roundToInt()),
                    maxLabel = stringResource(R.string.settings_pressure_max, (draft.maxPressure * 100).roundToInt()),
                    tag = "pressure", livePressure = pressure, previewColor = color,
                    onMinChange = { draft = draft.copy(minPressure = it) },
                    onMaxChange = { draft = draft.copy(maxPressure = it) },
                    onDragStart = { dragging = true }, onDragEnd = finishDrag, onDragCancel = cancelDrag,
                )
                Text(stringResource(R.string.settings_pressure_dead_zones), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.settings_pressure_width), style = MaterialTheme.typography.titleMedium)
                EndpointRangeBar(
                    minValue = draft.minWidth, maxValue = draft.maxWidth,
                    range = AdvancedPressureSettings.MIN_WIDTH..AdvancedPressureSettings.MAX_WIDTH,
                    minAllowed = AdvancedPressureSettings.MIN_WIDTH..draft.maxWidth,
                    maxAllowed = draft.minWidth..AdvancedPressureSettings.MAX_WIDTH,
                    minLabel = stringResource(R.string.settings_pressure_width_min, formatBrushSize(draft.minWidth)),
                    maxLabel = stringResource(R.string.settings_pressure_width_max, formatBrushSize(draft.maxWidth)),
                    tag = "pressure-width", livePressure = null, previewColor = color,
                    onMinChange = { draft = draft.copy(minWidth = it) },
                    onMaxChange = { draft = draft.copy(maxWidth = it) },
                    onDragStart = { dragging = true }, onDragEnd = finishDrag, onDragCancel = cancelDrag,
                )
                WidthPreview(draft, color)
                Text(stringResource(R.string.settings_pressure_scale_description), style = MaterialTheme.typography.bodySmall)
                TextButton(
                    onClick = { draft = AdvancedPressureSettings(); onSettingsChange(draft) },
                    modifier = Modifier.testTag("pressure-reset"),
                ) { Text(stringResource(R.string.settings_pressure_reset)) }
                if (onDeletePen != null) {
                    HorizontalDivider()
                    TextButton(
                        onClick = onDeletePen,
                        enabled = canDeletePen,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.testTag("pen-preset-delete"),
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = null)
                        Text(stringResource(R.string.canvas_delete_pen), Modifier.padding(start = 8.dp))
                    }
                    if (!canDeletePen) {
                        Text(stringResource(R.string.canvas_keep_one_pen), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

internal fun stylusTipPressure(event: MotionEvent): Float? {
    when (event.actionMasked) {
        MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> return 0f
        MotionEvent.ACTION_POINTER_UP -> if (event.getToolType(event.actionIndex) == MotionEvent.TOOL_TYPE_STYLUS) return 0f
        MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_HOVER_EXIT -> return 0f
    }
    for (index in 0 until event.pointerCount) {
        if (event.getToolType(index) == MotionEvent.TOOL_TYPE_STYLUS) {
            val pressure = event.getPressure(index)
            return if (pressure.isFinite()) pressure.coerceIn(0f, 1f) else 0f
        }
    }
    return null
}

@Composable
private fun EndpointRangeBar(
    minValue: Float, maxValue: Float, range: ClosedFloatingPointRange<Float>,
    minAllowed: ClosedFloatingPointRange<Float>, maxAllowed: ClosedFloatingPointRange<Float>,
    minLabel: String, maxLabel: String, tag: String, livePressure: Float?,
    previewColor: Color,
    onMinChange: (Float) -> Unit, onMaxChange: (Float) -> Unit,
    onDragStart: () -> Unit, onDragEnd: () -> Unit, onDragCancel: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column {
        Text(minLabel, style = MaterialTheme.typography.labelLarge)
        BoxWithConstraints(Modifier.fillMaxWidth().height(156.dp).testTag("$tag-bar")) {
            val trackWidth = maxWidth - 48.dp
            val trackWidthPx = with(LocalDensity.current) { trackWidth.toPx() }
            fun fraction(value: Float) = (value - range.start) / (range.endInclusive - range.start)
            Canvas(Modifier.fillMaxSize()) {
                val left = 24.dp.toPx()
                val right = size.width - left
                val centerY = size.height / 2
                val minX = left + fraction(minValue) * (right - left)
                val maxX = left + fraction(maxValue) * (right - left)
                if (livePressure != null) {
                    drawLine(colors.onSurface.copy(alpha = 0.12f), Offset(left, centerY), Offset(right, centerY), 16.dp.toPx())
                    drawLine(colors.primary.copy(alpha = 0.28f), Offset(minX, centerY), Offset(maxX, centerY), 16.dp.toPx())
                    val liveX = left + livePressure * (right - left)
                    drawLine(colors.primary, Offset(left, centerY), Offset(liveX, centerY), 4.dp.toPx())
                    drawLine(colors.onSurface, Offset(liveX, centerY - 14.dp.toPx()), Offset(liveX, centerY + 14.dp.toPx()), 2.dp.toPx())
                } else {
                    fun wedge(x1: Float, x2: Float, w1: Float, w2: Float) = Path().apply {
                        moveTo(x1, centerY - w1.dp.toPx() / 2)
                        lineTo(x2, centerY - w2.dp.toPx() / 2)
                        lineTo(x2, centerY + w2.dp.toPx() / 2)
                        lineTo(x1, centerY + w1.dp.toPx() / 2)
                        close()
                    }
                    drawPath(wedge(left, right, range.start, range.endInclusive), colors.surfaceContainerHighest)
                    drawPath(wedge(minX, maxX, minValue, maxValue), previewColor)
                }
                drawLine(colors.primary, Offset(minX, 48.dp.toPx()), Offset(minX, centerY), 2.dp.toPx())
                drawLine(colors.primary, Offset(maxX, centerY), Offset(maxX, size.height - 48.dp.toPx()), 2.dp.toPx())
            }
            EndpointHandle(
                value = minValue, range = range, allowed = minAllowed, trackWidthPx = trackWidthPx,
                label = minLabel, tag = "$tag-min-handle",
                modifier = Modifier.offset(x = trackWidth * fraction(minValue)),
                onChange = onMinChange, onDragStart = onDragStart, onDragEnd = onDragEnd, onDragCancel = onDragCancel,
            )
            EndpointHandle(
                value = maxValue, range = range, allowed = maxAllowed, trackWidthPx = trackWidthPx,
                label = maxLabel, tag = "$tag-max-handle",
                modifier = Modifier.offset(x = trackWidth * fraction(maxValue), y = 108.dp),
                onChange = onMaxChange, onDragStart = onDragStart, onDragEnd = onDragEnd, onDragCancel = onDragCancel,
            )
        }
        Text(maxLabel, style = MaterialTheme.typography.labelLarge)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(if (livePressure != null) "0%" else formatBrushSize(range.start), style = MaterialTheme.typography.bodySmall)
            Text(if (livePressure != null) "100%" else formatBrushSize(range.endInclusive), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun EndpointHandle(
    value: Float, range: ClosedFloatingPointRange<Float>, allowed: ClosedFloatingPointRange<Float>,
    trackWidthPx: Float, label: String, tag: String, modifier: Modifier,
    onChange: (Float) -> Unit, onDragStart: () -> Unit, onDragEnd: () -> Unit, onDragCancel: () -> Unit,
) {
    val currentValue by rememberUpdatedState(value)
    val currentAllowed by rememberUpdatedState(allowed)
    val changeValue by rememberUpdatedState(onChange)
    val startDrag by rememberUpdatedState(onDragStart)
    val endDrag by rememberUpdatedState(onDragEnd)
    val cancelDrag by rememberUpdatedState(onDragCancel)
    fun quantize(candidate: Float): Float = ((candidate * 100).roundToInt() / 100f)
        .coerceIn(currentAllowed.start, currentAllowed.endInclusive)
    Box(
        modifier.size(48.dp).testTag(tag).semantics {
            contentDescription = label
            progressBarRangeInfo = ProgressBarRangeInfo(value, range)
            setProgress { candidate ->
                if (!candidate.isFinite()) return@setProgress false
                startDrag(); changeValue(quantize(candidate)); endDrag(); true
            }
        }.pointerInput(trackWidthPx) {
            var dragValue = 0f
            detectHorizontalDragGestures(
                onDragStart = { dragValue = currentValue; startDrag() },
                onDragEnd = { endDrag() }, onDragCancel = { cancelDrag() },
            ) { change, amount ->
                change.consume()
                dragValue = (dragValue + amount / trackWidthPx * (range.endInclusive - range.start))
                    .coerceIn(currentAllowed.start, currentAllowed.endInclusive)
                changeValue(quantize(dragValue))
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(24.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
        Box(Modifier.size(8.dp).background(MaterialTheme.colorScheme.onPrimary, CircleShape))
    }
}

@Composable
private fun WidthPreview(settings: AdvancedPressureSettings, color: Color) {
    val description = stringResource(R.string.settings_pressure_width_preview)
    Canvas(Modifier.fillMaxWidth().height(48.dp).testTag("pressure-width-preview").semantics { contentDescription = description }) {
        val centerY = size.height / 2
        drawPath(Path().apply {
            moveTo(0f, centerY - settings.minWidth.dp.toPx() / 2)
            lineTo(size.width, centerY - settings.maxWidth.dp.toPx() / 2)
            lineTo(size.width, centerY + settings.maxWidth.dp.toPx() / 2)
            lineTo(0f, centerY + settings.minWidth.dp.toPx() / 2)
            close()
        }, color)
    }
}
