package com.lavacrafter.notes.canvas.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.canvas.tools.BrushPresetId
import com.lavacrafter.notes.canvas.tools.BrushPresetState
import com.lavacrafter.notes.canvas.tools.brushSizeForSlider
import com.lavacrafter.notes.canvas.tools.formatBrushSize
import com.lavacrafter.notes.canvas.tools.formatRgbHex
import com.lavacrafter.notes.canvas.tools.sizeFamily
import com.lavacrafter.notes.canvas.tools.sliderForBrushSize
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.ui.design.LavaSpacing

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
) {
    val presets = when (toolType) {
        ToolType.PEN -> penPresets.filter { it.id in penPresetIds }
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
        title = stringResource(
            if (toolType == ToolType.PEN) R.string.canvas_fountain_pen_settings else R.string.canvas_highlighter_settings,
        ),
        onClose = onClose,
    ) {
        BrushSettingsSection(stringResource(R.string.canvas_brush_type)) {
            Row(horizontalArrangement = Arrangement.spacedBy(LavaSpacing.small)) {
                presets.forEach { preset ->
                    PresetSelector(
                        preset = preset,
                        selected = preset.id == selectedPreset.id,
                        onClick = { if (preset.id != selectedPreset.id) onPresetSelected(preset.id) },
                    )
                }
            }
        }
        BrushSettingsSection(
            stringResource(R.string.canvas_thickness_value, formatBrushSize(selectedPreset.size)),
        ) {
            Slider(
                value = sliderForBrushSize(selectedPreset.kind.sizeFamily(), selectedPreset.size),
                onValueChange = { selectedPreset.size = brushSizeForSlider(selectedPreset.kind.sizeFamily(), it) },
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

private val penPresetIds = setOf(BrushPresetId.DefaultPen1, BrushPresetId.DefaultPen2, BrushPresetId.DefaultPencil)
private val highlighterPresetIds = setOf(BrushPresetId.DefaultHighlighter1, BrushPresetId.DefaultHighlighter2)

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
private fun PresetSelector(preset: BrushPresetState, selected: Boolean, onClick: () -> Unit) {
    val chipWidth by animateDpAsState(if (selected) 120.dp else 112.dp, label = "brush-preset-width")
    FilterChip(
        selected = selected,
        onClick = onClick,
        modifier = Modifier
            .width(chipWidth)
            .animateContentSize()
            .semantics { this.selected = selected },
        label = {
            Text(
                text = stringResource(presetNameResource(preset.id)),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        leadingIcon = {
            Box(Modifier.size(10.dp).background(preset.effectiveColor, CircleShape))
        },
    )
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
