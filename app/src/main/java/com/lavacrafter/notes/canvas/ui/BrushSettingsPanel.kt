// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import com.lavacrafter.notes.AdvancedPressureSettingsScreen
import com.lavacrafter.notes.R
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.canvas.tools.BrushPresetId
import com.lavacrafter.notes.canvas.tools.BrushPresetState
import com.lavacrafter.notes.canvas.tools.brushSizeForSlider
import com.lavacrafter.notes.canvas.tools.formatBrushSize
import com.lavacrafter.notes.canvas.tools.sizeFamily
import com.lavacrafter.notes.canvas.tools.sliderForBrushSize
import com.lavacrafter.notes.data.BrushKind
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.ui.design.LavaSpacing
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * The first level of the pen and highlighter panel: presets, thickness (and transparency for a
 * highlighter) and a row of inks. Tapping the selected pen again opens [onOpenPen], the pen's own
 * page; the custom ink opens [onOpenColor]. Both are second levels of the same panel.
 */
@Composable
internal fun BrushSettingsPanel(
    toolType: ToolType,
    selectedPenPresetId: BrushPresetId,
    onSelectedPenPresetIdChange: (BrushPresetId) -> Unit,
    selectedHighlighterPresetId: BrushPresetId,
    onSelectedHighlighterPresetIdChange: (BrushPresetId) -> Unit,
    penPresets: List<BrushPresetState>,
    highlighterPresets: List<BrushPresetState>,
    onOpenColor: (BrushPresetId) -> Unit = {},
    onPickColor: (BrushPresetId, Color) -> Unit = { _, _ -> },
    onOpenPen: (BrushPresetId) -> Unit = {},
    onAddPenPreset: (BrushKind?) -> Unit = {},
    onPenPresetEdited: (BrushPresetId) -> Unit = {},
    onMovePenPreset: (BrushPresetId, Int) -> Unit = { _, _ -> },
) {
    val presets = when (toolType) {
        ToolType.PEN -> penPresets
        ToolType.HIGHLIGHTER -> highlighterPresets.filter { it.id in highlighterPresetIds }
        else -> emptyList()
    }
    if (presets.isEmpty()) return

    val selectedId = if (toolType == ToolType.PEN) selectedPenPresetId else selectedHighlighterPresetId
    val selectedPreset = presets.firstOrNull { it.id == selectedId } ?: presets.first()
    val onPresetSelected: (BrushPresetId) -> Unit = if (toolType == ToolType.PEN) {
        onSelectedPenPresetIdChange
    } else {
        onSelectedHighlighterPresetIdChange
    }

    BrushSettingsScaffold(
        automationTag = if (toolType == ToolType.PEN) AutomationTags.canvasPenPanel else AutomationTags.canvasHighlighterPanel,
    ) {
        val sizeFamily = selectedPreset.kind.sizeFamily()
        val selectedIndex = presets.indexOf(selectedPreset)
        Column {
            if (toolType == ToolType.PEN) {
                PenPresetOptions(
                    presets = presets,
                    selectedId = selectedPreset.id,
                    onSelect = onPresetSelected,
                    onOpenSelected = onOpenPen,
                    onAdd = onAddPenPreset,
                    onMove = onMovePenPreset,
                )
            } else {
                Row {
                    presets.forEachIndexed { index, preset ->
                        PenSlot(
                            preset = preset,
                            name = presetDisplayName(preset, index),
                            selected = preset.id == selectedPreset.id,
                            opensPage = false,
                            onClick = { onPresetSelected(preset.id) },
                        )
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SelectedPenLabel(
                name = presetDisplayName(selectedPreset, selectedIndex),
                onOpen = if (toolType == ToolType.PEN) ({ onOpenPen(selectedPreset.id) }) else null,
            )
        }
        StepSlider(
            value = sliderForBrushSize(sizeFamily, selectedPreset.size),
            onValueChange = {
                selectedPreset.size = brushSizeForSlider(sizeFamily, it)
                onPenPresetEdited(selectedPreset.id)
            },
            valueLabel = formatBrushSize(selectedPreset.size),
            description = stringResource(R.string.canvas_thickness),
            decreaseDescription = stringResource(R.string.canvas_thinner),
            increaseDescription = stringResource(R.string.canvas_thicker),
            modifier = Modifier.testTag("brush-thickness"),
        )
        if (toolType == ToolType.HIGHLIGHTER) {
            val transparency = (1f - selectedPreset.alpha).coerceIn(0f, MAX_HIGHLIGHTER_TRANSPARENCY)
            StepSlider(
                value = transparency,
                onValueChange = { selectedPreset.alpha = 1f - it },
                valueRange = 0f..MAX_HIGHLIGHTER_TRANSPARENCY,
                ticks = 9,
                valueLabel = "${(transparency * 100).roundToInt()}%",
                description = stringResource(R.string.canvas_transparency),
                decreaseDescription = stringResource(R.string.canvas_less_transparent),
                increaseDescription = stringResource(R.string.canvas_more_transparent),
                modifier = Modifier.testTag("brush-transparency"),
            )
        }
        InkPalette(
            palette = if (toolType == ToolType.PEN) PenPaletteColors else HighlighterPaletteColors,
            current = selectedPreset.color,
            onPick = { onPickColor(selectedPreset.id, it) },
            onCustom = { onOpenColor(selectedPreset.id) },
        )
    }
}

private const val MAX_HIGHLIGHTER_TRANSPARENCY = 0.9f

/**
 * The second level for one pen, opened by tapping the selected pen again: its name, its pressure
 * settings, and deleting it.
 */
@Composable
internal fun PenDetailsPanel(
    preset: BrushPresetState,
    displayName: String,
    canDelete: Boolean,
    onBack: () -> Unit,
    onEdited: () -> Unit,
    onDelete: () -> Unit,
    onKindChange: (BrushKind) -> Unit = {},
) {
    var pressureOpen by remember(preset.id) { mutableStateOf(false) }
    if (pressureOpen) {
        Dialog(
            onDismissRequest = { pressureOpen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(Modifier.widthIn(max = 760.dp).fillMaxSize(), shape = MaterialTheme.shapes.large) {
                // Name and delete are on the pen's page, not repeated here.
                AdvancedPressureSettingsScreen(
                    settings = preset.pressureSettings,
                    color = preset.effectiveColor,
                    penName = displayName,
                    onSettingsChange = {
                        preset.pressureSettings = it
                        onEdited()
                    },
                    onNavigateBack = { pressureOpen = false },
                )
            }
        }
    }
    Column(
        modifier = Modifier
            .automationTag(AutomationTags.canvasPenPanel)
            .verticalScroll(rememberScrollState())
            .padding(LavaSpacing.large),
        verticalArrangement = Arrangement.spacedBy(LavaSpacing.medium),
    ) {
        PanelPageHeader(title = displayName, onBack = onBack)
        // A new pen copies the last one edited; its kind is chosen here.
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            penKinds.forEachIndexed { index, kind ->
                SegmentedButton(
                    selected = preset.kind == kind,
                    onClick = { onKindChange(kind) },
                    shape = SegmentedButtonDefaults.itemShape(index, penKinds.size),
                    modifier = Modifier.testTag("pen-kind-${kind.name}"),
                ) {
                    Text(stringResource(brushKindNameResource(kind)), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        var nameDraft by remember(preset.id) { mutableStateOf(preset.name.orEmpty()) }
        var nameEdited by remember(preset.id) { mutableStateOf(false) }
        val focusManager = LocalFocusManager.current
        OutlinedTextField(
            value = nameDraft,
            onValueChange = {
                if (it.codePointCount(0, it.length) <= 10) {
                    nameDraft = it
                    nameEdited = true
                    if (it.isNotBlank() && preset.rename(it)) onEdited()
                }
            },
            label = { Text(stringResource(R.string.canvas_pen_name)) },
            placeholder = { Text(displayName) },
            supportingText = { Text(stringResource(R.string.canvas_pen_name_length)) },
            isError = nameEdited && nameDraft.isBlank(),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
            modifier = Modifier.fillMaxWidth().testTag("pen-preset-name"),
        )
        TextButton(
            onClick = { pressureOpen = true },
            modifier = Modifier.testTag("pen-pressure-${preset.id.value}"),
        ) {
            Text(stringResource(R.string.canvas_pressure_settings_entry))
        }
        TextButton(
            onClick = onDelete,
            enabled = canDelete,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.testTag("pen-preset-delete"),
        ) {
            Icon(Icons.Default.Delete, contentDescription = null)
            Text(stringResource(R.string.canvas_delete_pen), Modifier.padding(start = LavaSpacing.small))
        }
        if (!canDelete) {
            Text(stringResource(R.string.canvas_keep_one_pen), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** The top row of a panel's second level: back, and what the page is about. */
@Composable
internal fun PanelPageHeader(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack, modifier = Modifier.testTag("panel-page-back")) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.canvas_back))
        }
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

private val penKinds = listOf(BrushKind.FOUNTAIN_PEN, BrushKind.BALLPOINT_PEN, BrushKind.PENCIL)
private val highlighterPresetIds = setOf(BrushPresetId.DefaultHighlighter1, BrushPresetId.DefaultHighlighter2)

@Composable
private fun PenPresetOptions(
    presets: List<BrushPresetState>, selectedId: BrushPresetId,
    onSelect: (BrushPresetId) -> Unit, onOpenSelected: (BrushPresetId) -> Unit,
    onAdd: (BrushKind?) -> Unit, onMove: (BrushPresetId, Int) -> Unit,
) {
    val scroll = rememberScrollState()
    val haptics = LocalHapticFeedback.current
    val slotWidth = with(LocalDensity.current) { PenShelfMetrics.slotWidth.toPx() }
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
    // The pens scroll; adding stays at the end, always in view.
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        Row(
            Modifier.weight(1f).onSizeChanged { viewportWidth = it.width.toFloat() }
                .horizontalScroll(scroll).testTag("pen-preset-options"),
            verticalAlignment = Alignment.Bottom,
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
                    PenSlot(
                        preset = preset, selected = preset.id == selectedId, opensPage = true,
                        onClick = { if (preset.id != selectedId) onSelect(preset.id) else onOpenSelected(preset.id) },
                        name = presetDisplayName(preset, index),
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
        }
        AddPenSlot(onAdd)
    }
}

@Composable
private fun BrushSettingsScaffold(
    automationTag: String?,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    // No title or close button: the panel sits at its tool button, which closes it, as do the page and the back key.
    Column(
        modifier = Modifier
            .automationTag(automationTag)
            .verticalScroll(rememberScrollState())
            .padding(LavaSpacing.large),
        verticalArrangement = Arrangement.spacedBy(LavaSpacing.medium),
        content = content,
    )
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

/** One pen standing in the shelf. Its name is what a screen reader says for it. */
@Composable
private fun PenSlot(
    preset: BrushPresetState,
    name: String,
    selected: Boolean,
    opensPage: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val position = sliderForBrushSize(preset.kind.sizeFamily(), preset.size)
    // The ink sample grows with the thickness slider; a highlighter's is broader.
    val sample = if (preset.kind == BrushKind.HIGHLIGHTER) 3.dp + 5.dp * position else 1.dp + 4.dp * position
    val openLabel = stringResource(R.string.canvas_open_pen_page)
    Box(
        modifier
            .testTag("pen-preset-${preset.id.value}")
            .clickable(onClickLabel = if (selected && opensPage) openLabel else null, onClick = onClick)
            .semantics {
                contentDescription = name
                this.selected = selected
            },
    ) {
        PenShelfPen(preset.kind, preset.effectiveColor, selected, sampleStrokeWidth = sample)
    }
}

/** The empty slot at the end of the shelf: a tap adds a copy of the last pen edited. */
@Composable
private fun AddPenSlot(onAdd: (BrushKind?) -> Unit) {
    val outline = MaterialTheme.colorScheme.outline
    Box(
        Modifier.size(PenShelfMetrics.slotWidth, PenShelfMetrics.height)
            .testTag("pen-preset-add")
            .clickable { onAdd(null) }
            .drawBehind {
                val inset = 6.dp.toPx()
                val top = PenShelfMetrics.headroom.toPx()
                drawRoundRect(
                    color = outline,
                    topLeft = Offset(inset, top),
                    size = Size(size.width - inset * 2, size.height - top - inset),
                    cornerRadius = CornerRadius(10.dp.toPx()),
                    style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))),
                )
            },
    ) {
        Icon(
            Icons.Default.Add,
            contentDescription = stringResource(R.string.canvas_new_pen),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.Center).padding(top = PenShelfMetrics.headroom - 6.dp),
        )
    }
}

/** Under the shelf: the selected pen's name, and for a pen the way into its page. */
@Composable
private fun SelectedPenLabel(name: String, onOpen: (() -> Unit)?) {
    val row = Modifier.fillMaxWidth().heightIn(min = 40.dp)
    Row(
        if (onOpen == null) row else row.clickable(onClick = onOpen).testTag("pen-open-page"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            name,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).padding(start = LavaSpacing.small),
        )
        if (onOpen != null) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = stringResource(R.string.canvas_open_pen_page),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
internal fun presetDisplayName(preset: BrushPresetState, index: Int): String =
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

internal fun presetNameResource(id: BrushPresetId): Int = when (id) {
    BrushPresetId.DefaultPen1 -> R.string.canvas_brush_pen_1
    BrushPresetId.DefaultPen2 -> R.string.canvas_brush_pen_2
    BrushPresetId.DefaultPencil -> R.string.canvas_brush_pencil
    BrushPresetId.DefaultHighlighter1 -> R.string.canvas_brush_highlighter_1
    BrushPresetId.DefaultHighlighter2 -> R.string.canvas_brush_highlighter_2
    else -> R.string.canvas_fountain_pen
}
