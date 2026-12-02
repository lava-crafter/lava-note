// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.FilterChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.lavacrafter.notes.R
import com.lavacrafter.notes.AdvancedPressureSettingsScreen
import com.lavacrafter.notes.data.BrushKind
import com.lavacrafter.notes.canvas.tools.BrushPresetId
import com.lavacrafter.notes.canvas.tools.BrushPresetState
import com.lavacrafter.notes.canvas.tools.brushSizeForSlider
import com.lavacrafter.notes.canvas.tools.formatBrushSize
import com.lavacrafter.notes.canvas.tools.formatRgbHex
import com.lavacrafter.notes.canvas.tools.sizeFamily
import com.lavacrafter.notes.canvas.tools.sliderForBrushSize
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.ui.design.LavaSpacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.roundToInt

/** Compact brush-only panel. Complete color editing intentionally lives in [ColorSettingsPanel]. */
@Composable
internal fun BrushSettingsPanel(
    toolType: ToolType,
    selectedPenPresetId: BrushPresetId,
    onSelectedPenPresetIdChange: (BrushPresetId) -> Unit,
    selectedHighlighterPresetId: BrushPresetId,
    onSelectedHighlighterPresetIdChange: (BrushPresetId) -> Unit,
    penPresets: List<BrushPresetState>,
    highlighterPresets: List<BrushPresetState>,
    onClose: () -> Unit,
    onOpenColor: (BrushPresetId) -> Unit = {},
    onAddPenPreset: (BrushKind?) -> Unit = {},
    onPenPresetEdited: (BrushPresetId) -> Unit = {},
    onDeletePenPreset: (BrushPresetId) -> Unit = {},
    onMovePenPreset: (BrushPresetId, Int) -> Unit = { _, _ -> },
) {
    val presets = when (toolType) {
        ToolType.PEN -> penPresets
        ToolType.HIGHLIGHTER -> highlighterPresets.filter { it.id in highlighterPresetIds }
        else -> emptyList()
    }
    if (presets.isEmpty()) return
    var pressureTarget by remember { mutableStateOf<BrushPresetId?>(null) }
    val pressurePreset = penPresets.firstOrNull { it.id == pressureTarget }
    if (pressurePreset != null) {
        Dialog(
            onDismissRequest = { pressureTarget = null },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(Modifier.widthIn(max = 760.dp).fillMaxSize(), shape = MaterialTheme.shapes.large) {
                AdvancedPressureSettingsScreen(
                    settings = pressurePreset.pressureSettings,
                    color = pressurePreset.effectiveColor,
                    penName = presetDisplayName(pressurePreset, penPresets.indexOf(pressurePreset)),
                    customPenName = pressurePreset.name,
                    onNameChange = {
                        if (pressurePreset.rename(it)) onPenPresetEdited(pressurePreset.id)
                    },
                    onSettingsChange = {
                        pressurePreset.pressureSettings = it
                        onPenPresetEdited(pressurePreset.id)
                    },
                    onNavigateBack = { pressureTarget = null },
                    onDeletePen = {
                        onDeletePenPreset(pressurePreset.id)
                        pressureTarget = null
                    },
                    canDeletePen = penPresets.size > 1,
                )
            }
        }
    }

    val selectedId = if (toolType == ToolType.PEN) selectedPenPresetId else selectedHighlighterPresetId
    val selectedPreset = presets.firstOrNull { it.id == selectedId } ?: presets.first()
    val onPresetSelected: (BrushPresetId) -> Unit = if (toolType == ToolType.PEN) {
        onSelectedPenPresetIdChange
    } else {
        onSelectedHighlighterPresetIdChange
    }

    BrushSettingsScaffold(
        title = stringResource(
            if (toolType == ToolType.PEN) R.string.canvas_fountain_pen_settings else R.string.canvas_highlighter_settings,
        ),
        onClose = onClose,
    ) {
        BrushSettingsSection(stringResource(R.string.canvas_brush_type)) {
            if (toolType == ToolType.PEN) {
                PenPresetOptions(
                    presets = presets,
                    selectedId = selectedPreset.id,
                    onSelect = onPresetSelected,
                    onOpenPressure = { pressureTarget = it },
                    onAdd = onAddPenPreset,
                    onMove = onMovePenPreset,
                )
                Text(stringResource(R.string.canvas_reorder_pens_hint), style = MaterialTheme.typography.bodySmall)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(LavaSpacing.small)) {
                    presets.forEachIndexed { index, preset ->
                        PresetSelector(
                            preset = preset,
                            selected = preset.id == selectedPreset.id,
                            onClick = { onPresetSelected(preset.id) },
                            name = presetDisplayName(preset, index),
                            onOpenPressure = null,
                        )
                    }
                }
            }
        }
        BrushSettingsSection(
            stringResource(R.string.canvas_thickness_value, formatBrushSize(selectedPreset.size)),
        ) {
            Slider(
                value = sliderForBrushSize(selectedPreset.kind.sizeFamily(), selectedPreset.size),
                onValueChange = {
                    selectedPreset.size = brushSizeForSlider(selectedPreset.kind.sizeFamily(), it)
                    onPenPresetEdited(selectedPreset.id)
                },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(formatBrushSize(brushSizeForSlider(selectedPreset.kind.sizeFamily(), 0f)))
                Text(formatBrushSize(brushSizeForSlider(selectedPreset.kind.sizeFamily(), 1f)))
            }
        }
        if (toolType == ToolType.HIGHLIGHTER) {
            val transparency = 1f - selectedPreset.alpha
            BrushSettingsSection(
                stringResource(R.string.canvas_transparency_value, (transparency * 100).toInt()),
            ) {
                Slider(
                    value = transparency.coerceIn(0f, 0.9f),
                    onValueChange = { selectedPreset.alpha = 1f - it },
                    valueRange = 0f..0.9f,
                )
            }
        }
        BrushSettingsSection(stringResource(R.string.canvas_colors)) {
            ColorNavigationRow(selectedPreset.effectiveColor) { onOpenColor(selectedPreset.id) }
        }
    }
}

private val highlighterPresetIds = setOf(BrushPresetId.DefaultHighlighter1, BrushPresetId.DefaultHighlighter2)
private val penPresetWidth = 176.dp

@Composable
private fun PenPresetOptions(
    presets: List<BrushPresetState>, selectedId: BrushPresetId,
    onSelect: (BrushPresetId) -> Unit, onOpenPressure: (BrushPresetId) -> Unit,
    onAdd: (BrushKind?) -> Unit, onMove: (BrushPresetId, Int) -> Unit,
) {
    val scroll = rememberScrollState()
    val haptics = LocalHapticFeedback.current
    val slotWidth = with(LocalDensity.current) { (penPresetWidth + LavaSpacing.small).toPx() }
    val edgeWidth = with(LocalDensity.current) { 48.dp.toPx() }
    val scrollSpeed = with(LocalDensity.current) { 600.dp.toPx() }
    val elevation = with(LocalDensity.current) { 6.dp.toPx() }
    var viewportWidth by remember { mutableFloatStateOf(0f) }
    var draggedId by remember { mutableStateOf<BrushPresetId?>(null) }
    var startIndex by remember { mutableStateOf(0) }
    var startScroll by remember { mutableStateOf(0) }
    var pointerX by remember { mutableFloatStateOf(0f) }
    var dragDistance by remember { mutableFloatStateOf(0f) }
    val currentPresets by rememberUpdatedState(presets)
    val movePreset by rememberUpdatedState(onMove)
    fun dragTranslation() = dragDistance + scroll.value - startScroll
    fun targetIndex() = (startIndex + dragTranslation() / slotWidth).roundToInt().coerceIn(0, currentPresets.lastIndex)
    val target = if (draggedId == null) -1 else targetIndex()

    LaunchedEffect(selectedId, scroll.maxValue, draggedId) {
        if (draggedId == null && presets.last().id == selectedId) scroll.animateScrollTo(scroll.maxValue)
    }
    LaunchedEffect(draggedId) {
        if (draggedId == null) return@LaunchedEffect
        while (isActive) {
            delay(16)
            val direction = when {
                pointerX < edgeWidth -> -((edgeWidth - pointerX) / edgeWidth).coerceIn(0f, 1f)
                pointerX > viewportWidth - edgeWidth -> ((pointerX - viewportWidth + edgeWidth) / edgeWidth).coerceIn(0f, 1f)
                else -> 0f
            }
            if (direction != 0f) scroll.scrollBy(direction * scrollSpeed * 0.016f)
        }
    }
    Row(
        Modifier.fillMaxWidth().onSizeChanged { viewportWidth = it.width.toFloat() }
            .horizontalScroll(scroll).testTag("pen-preset-options"),
        horizontalArrangement = Arrangement.spacedBy(LavaSpacing.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        presets.forEachIndexed { index, preset ->
            key(preset.id) {
                val isDragged = draggedId == preset.id
                val translation = when {
                    isDragged -> dragTranslation()
                    draggedId != null && index > startIndex && index <= target -> -slotWidth
                    draggedId != null && index >= target && index < startIndex -> slotWidth
                    else -> 0f
                }
                PresetSelector(
                    preset = preset, selected = preset.id == selectedId,
                    onClick = { if (preset.id != selectedId) onSelect(preset.id) },
                    name = presetDisplayName(preset, index),
                    onOpenPressure = { onOpenPressure(preset.id) },
                    modifier = Modifier.zIndex(if (isDragged) 1f else 0f).graphicsLayer {
                        translationX = translation
                        shadowElevation = if (isDragged) elevation else 0f
                    }.pointerInput(preset.id, slotWidth) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { position ->
                                startIndex = currentPresets.indexOfFirst { it.id == preset.id }
                                startScroll = scroll.value
                                dragDistance = 0f
                                pointerX = startIndex * slotWidth + position.x - startScroll
                                draggedId = preset.id
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            },
                            onDragEnd = {
                                movePreset(preset.id, targetIndex())
                                draggedId = null
                            },
                            onDragCancel = { draggedId = null },
                        ) { change, amount ->
                            change.consume()
                            dragDistance += amount.x
                            pointerX += amount.x
                        }
                    },
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onAdd(null) }, modifier = Modifier.testTag("pen-preset-add")) {
                Icon(Icons.Default.Add, contentDescription = null)
                Text(stringResource(R.string.canvas_new_pen), maxLines = 1)
            }
            Box {
                var chooseType by remember { mutableStateOf(false) }
                IconButton(onClick = { chooseType = true }, modifier = Modifier.testTag("pen-preset-add-type")) {
                    Icon(Icons.Default.ArrowDropDown, contentDescription = stringResource(R.string.canvas_new_pen_type))
                }
                DropdownMenu(expanded = chooseType, onDismissRequest = { chooseType = false }) {
                    listOf(BrushKind.FOUNTAIN_PEN, BrushKind.BALLPOINT_PEN, BrushKind.PENCIL).forEach { kind ->
                        DropdownMenuItem(
                            text = { Text(stringResource(brushKindNameResource(kind))) },
                            onClick = { chooseType = false; onAdd(kind) },
                            modifier = Modifier.testTag("pen-preset-create-${kind.name}"),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BrushSettingsScaffold(
    title: String,
    onClose: () -> Unit,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier
            .widthIn(min = 280.dp, max = 420.dp)
            .heightIn(max = 560.dp)
            .verticalScroll(rememberScrollState())
            .padding(LavaSpacing.large),
        verticalArrangement = Arrangement.spacedBy(LavaSpacing.medium),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            IconButton(onClick = onClose) {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.canvas_close))
            }
        }
        HorizontalDivider()
        content()
    }
}

@Composable
private fun BrushSettingsSection(
    title: String,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(LavaSpacing.small)) {
        Text(title, style = MaterialTheme.typography.labelLarge)
        content()
    }
}

@Composable
private fun PresetSelector(
    preset: BrushPresetState, selected: Boolean, onClick: () -> Unit,
    name: String, onOpenPressure: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val chipWidth by animateDpAsState(if (onOpenPressure != null) penPresetWidth else if (selected) 120.dp else 112.dp, label = "brush-preset-width")
    FilterChip(
        selected = selected,
        onClick = onClick,
        modifier = modifier
            .width(chipWidth)
            .animateContentSize()
            .testTag("pen-preset-${preset.id.value}")
            .semantics { this.selected = selected },
        label = {
            Text(
                text = name,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        leadingIcon = {
            Box(Modifier.size(10.dp).background(preset.effectiveColor, CircleShape))
        },
        trailingIcon = onOpenPressure?.let { open ->
            {
                IconButton(onClick = open, modifier = Modifier.size(48.dp).testTag("pen-pressure-${preset.id.value}")) {
                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.settings_advanced_pressure))
                }
            }
        },
    )
}

@Composable
private fun presetDisplayName(preset: BrushPresetState, index: Int): String =
    preset.name ?: if (preset.id in setOf(BrushPresetId.DefaultPen1, BrushPresetId.DefaultPen2, BrushPresetId.DefaultPencil,
            BrushPresetId.DefaultHighlighter1, BrushPresetId.DefaultHighlighter2)) {
        stringResource(presetNameResource(preset.id))
    } else stringResource(
        R.string.canvas_custom_pen,
        stringResource(brushKindNameResource(preset.kind)),
        index + 1,
    )

private fun brushKindNameResource(kind: BrushKind): Int = when (kind) {
    BrushKind.FOUNTAIN_PEN -> R.string.canvas_fountain_pen
    BrushKind.BALLPOINT_PEN -> R.string.canvas_ballpoint_pen
    BrushKind.PENCIL -> R.string.canvas_brush_pencil
    BrushKind.HIGHLIGHTER -> R.string.canvas_highlighter_settings
}

@Composable
private fun ColorNavigationRow(color: Color, onClick: () -> Unit) {
    val description = stringResource(R.string.canvas_edit_color, formatRgbHex(color))
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = description; role = Role.Button }
            .clickable(onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = LavaSpacing.medium, vertical = LavaSpacing.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(20.dp).background(color, CircleShape))
            Text(formatRgbHex(color), modifier = Modifier.padding(start = LavaSpacing.medium).weight(1f))
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
        }
    }
}

internal fun presetNameResource(id: BrushPresetId): Int = when (id) {
    BrushPresetId.DefaultPen1 -> R.string.canvas_brush_pen_1
    BrushPresetId.DefaultPen2 -> R.string.canvas_brush_pen_2
    BrushPresetId.DefaultPencil -> R.string.canvas_brush_pencil
    BrushPresetId.DefaultHighlighter1 -> R.string.canvas_brush_highlighter_1
    BrushPresetId.DefaultHighlighter2 -> R.string.canvas_brush_highlighter_2
    else -> R.string.canvas_fountain_pen
}
