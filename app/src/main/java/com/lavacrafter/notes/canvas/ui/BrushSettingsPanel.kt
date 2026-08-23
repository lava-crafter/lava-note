package com.lavacrafter.notes.canvas.ui

/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

import android.graphics.Color
import android.view.MotionEvent
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import com.lavacrafter.notes.R
import com.lavacrafter.notes.canvas.tools.BrushPresetId
import com.lavacrafter.notes.canvas.tools.BrushPresetState
import com.lavacrafter.notes.canvas.tools.brushSizeForSlider
import com.lavacrafter.notes.canvas.tools.changeBrightness
import com.lavacrafter.notes.canvas.tools.changeHueSaturation
import com.lavacrafter.notes.canvas.tools.colorBrightness
import com.lavacrafter.notes.canvas.tools.formatBrushSize
import com.lavacrafter.notes.canvas.tools.formatRgbHex
import com.lavacrafter.notes.canvas.tools.fountainPenStatusStrokeWidth
import com.lavacrafter.notes.canvas.tools.sizeFamily
import com.lavacrafter.notes.canvas.tools.sliderForBrushSize
import com.lavacrafter.notes.canvas.tools.supportsOpacity
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.ui.design.LavaSpacing

@Composable
private fun BrushPresetChip(
    preset: BrushPresetState,
    selected: Boolean,
    onClick: () -> Unit
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        modifier = Modifier.width(120.dp),
        label = {
            Text(
                text = preset.name ?: stringResource(
                    if (preset.kind.supportsOpacity()) R.string.canvas_tool_highlighter else R.string.canvas_fountain_pen,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        leadingIcon = {
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .background(preset.effectiveColor, CircleShape)
            )
        }
    )
}

@Composable
private fun BrushColorSwatches(
    colors: List<ComposeColor>,
    selectedColor: ComposeColor,
    onColorPick: (ComposeColor) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        colors.chunked(5).forEach { rowColors ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rowColors.forEach { color ->
                    val isSelected = color == selectedColor
                    val colorDescription = stringResource(R.string.canvas_pen_color_swatch, formatRgbHex(color))
                    Box(
                modifier = Modifier
                    .size(24.dp)
                    .semantics {
                        contentDescription = colorDescription
                        selected = isSelected
                        role = Role.RadioButton
                    }
                    .clickable { onColorPick(color) },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(if (isSelected) 20.dp else 16.dp)
                                .background(color, CircleShape)
                        )
                        if (isSelected) {
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .background(ComposeColor.White.copy(alpha = 0.18f), CircleShape)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun BrushSettingsPanel(
    toolType: ToolType,
    selectedPenPresetId: BrushPresetId,
    onSelectedPenPresetIdChange: (BrushPresetId) -> Unit,
    selectedHighlighterPresetId: BrushPresetId,
    onSelectedHighlighterPresetIdChange: (BrushPresetId) -> Unit,
    penPresets: List<BrushPresetState>,
    highlighterPresets: List<BrushPresetState>,
    onAddPenPreset: () -> Unit,
    onDeletePenPreset: (BrushPresetId) -> Unit,
    onClose: () -> Unit,
) {
    when (toolType) {
        ToolType.PEN -> FountainPenSettingsPanel(
            selectedPenPresetId = selectedPenPresetId,
            onSelectedPenPresetIdChange = onSelectedPenPresetIdChange,
            penPresets = penPresets,
            onAddPenPreset = onAddPenPreset,
            onDeletePenPreset = onDeletePenPreset,
            onClose = onClose,
        )
        ToolType.HIGHLIGHTER -> HighlighterSettingsPanel(
            selectedPresetId = selectedHighlighterPresetId,
            onSelectedPresetIdChange = onSelectedHighlighterPresetIdChange,
            presets = highlighterPresets,
            onClose = onClose,
        )
        ToolType.ERASER, ToolType.LASSO, ToolType.SHAPES -> Unit
    }
}

@Composable
private fun BrushSettingsScaffold(
    title: String,
    onClose: () -> Unit,
    headerActions: @Composable () -> Unit = {},
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val configuration = LocalConfiguration.current
    val panelMaxWidth = (configuration.screenWidthDp.dp - 32.dp).coerceIn(280.dp, 520.dp)
    val panelMaxHeight = (configuration.screenHeightDp.dp * 0.72f).coerceAtLeast(320.dp)
    Column(
        modifier = Modifier
            .width(panelMaxWidth)
            .heightIn(max = panelMaxHeight)
            .verticalScroll(rememberScrollState())
            .padding(LavaSpacing.large),
        verticalArrangement = Arrangement.spacedBy(LavaSpacing.medium),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                headerActions()
                TextButton(onClick = onClose) { Text(stringResource(R.string.canvas_done)) }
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
private fun BrushPresetRow(
    presets: List<BrushPresetState>,
    selectedPreset: BrushPresetState,
    onPresetSelected: (BrushPresetId) -> Unit,
    trailingContent: @Composable () -> Unit = {},
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(LavaSpacing.small),
    ) {
        presets.forEach { preset ->
            BrushPresetChip(
                preset = preset,
                selected = preset.id == selectedPreset.id,
                onClick = { onPresetSelected(preset.id) },
            )
        }
        trailingContent()
    }
}

@Composable
private fun FountainPenSettingsPanel(
    selectedPenPresetId: BrushPresetId,
    onSelectedPenPresetIdChange: (BrushPresetId) -> Unit,
    penPresets: List<BrushPresetState>,
    onAddPenPreset: () -> Unit,
    onDeletePenPreset: (BrushPresetId) -> Unit,
    onClose: () -> Unit,
) {
    val selectedPreset = penPresets.firstOrNull { it.id == selectedPenPresetId } ?: penPresets.first()
    val addPresetDescription = stringResource(R.string.canvas_add_fountain_pen_preset)
    var showManagementMenu by remember { androidx.compose.runtime.mutableStateOf(false) }
    var showAdvancedColorControls by remember { androidx.compose.runtime.mutableStateOf(false) }

    BrushSettingsScaffold(
        title = stringResource(R.string.canvas_fountain_pen_settings),
        onClose = onClose,
        headerActions = {
            Box {
                IconButton(onClick = { showManagementMenu = true }) {
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = stringResource(R.string.canvas_manage_fountain_pens),
                    )
                }
                DropdownMenu(
                    expanded = showManagementMenu,
                    onDismissRequest = { showManagementMenu = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.canvas_delete_selected_preset)) },
                        onClick = {
                            onDeletePenPreset(selectedPreset.id)
                            showManagementMenu = false
                        },
                        enabled = penPresets.size > 1,
                    )
                }
            }
        },
    ) {
        BrushSettingsSection(stringResource(R.string.canvas_presets)) {
            BrushPresetRow(
                presets = penPresets,
                selectedPreset = selectedPreset,
                onPresetSelected = onSelectedPenPresetIdChange,
                trailingContent = {
                    IconButton(
                        onClick = onAddPenPreset,
                        modifier = Modifier.semantics { contentDescription = addPresetDescription },
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null)
                    }
                },
            )
        }
        BrushSettingsSection(stringResource(R.string.canvas_thickness_value, formatBrushSize(selectedPreset.size))) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(LavaSpacing.small),
            ) {
                listOf(0.5f, 1f, 2f, 5f).forEach { size ->
                    ThicknessPresetChip(
                        presetSize = size,
                        color = selectedPreset.effectiveColor,
                        selected = selectedPreset.size == size,
                        onClick = { selectedPreset.size = size },
                    )
                }
            }
            Slider(
                value = sliderForBrushSize(selectedPreset.kind.sizeFamily(), selectedPreset.size),
                onValueChange = { selectedPreset.size = brushSizeForSlider(selectedPreset.kind.sizeFamily(), it) },
            )
        }
        BrushColorSection(
            selectedPreset = selectedPreset,
            showAdvancedColorControls = showAdvancedColorControls,
            onAdvancedColorControlsChange = { showAdvancedColorControls = it },
        )
    }
}

@Composable
private fun HighlighterSettingsPanel(
    selectedPresetId: BrushPresetId,
    onSelectedPresetIdChange: (BrushPresetId) -> Unit,
    presets: List<BrushPresetState>,
    onClose: () -> Unit,
) {
    val selectedPreset = presets.firstOrNull { it.id == selectedPresetId } ?: presets.first()
    var showAdvancedColorControls by remember { androidx.compose.runtime.mutableStateOf(false) }

    BrushSettingsScaffold(
        title = stringResource(R.string.canvas_highlighter_settings),
        onClose = onClose,
    ) {
        BrushSettingsSection(stringResource(R.string.canvas_presets)) {
            BrushPresetRow(
                presets = presets,
                selectedPreset = selectedPreset,
                onPresetSelected = onSelectedPresetIdChange,
            )
        }
        BrushSettingsSection(stringResource(R.string.canvas_thickness_value, formatBrushSize(selectedPreset.size))) {
            Slider(
                value = sliderForBrushSize(selectedPreset.kind.sizeFamily(), selectedPreset.size),
                onValueChange = { selectedPreset.size = brushSizeForSlider(selectedPreset.kind.sizeFamily(), it) },
            )
        }
        if (selectedPreset.kind.supportsOpacity()) {
            BrushSettingsSection(
                stringResource(R.string.canvas_opacity_value, (selectedPreset.alpha * 100).toInt()),
            ) {
                Slider(
                    value = selectedPreset.alpha,
                    onValueChange = { selectedPreset.alpha = it },
                    valueRange = 0.1f..1f,
                )
            }
        }
        BrushColorSection(
            selectedPreset = selectedPreset,
            showAdvancedColorControls = showAdvancedColorControls,
            onAdvancedColorControlsChange = { showAdvancedColorControls = it },
        )
    }
}

@Composable
private fun BrushColorSection(
    selectedPreset: BrushPresetState,
    showAdvancedColorControls: Boolean,
    onAdvancedColorControlsChange: (Boolean) -> Unit,
) {
    var brightness by remember(selectedPreset.id) {
        androidx.compose.runtime.mutableStateOf(colorBrightness(selectedPreset.color))
    }
    BrushSettingsSection(stringResource(R.string.canvas_colors)) {
        BrushColorSwatches(
            colors = legacyBrushColorSwatches,
            selectedColor = selectedPreset.color,
            onColorPick = { color ->
                selectedPreset.color = color.copy(alpha = 1f)
                brightness = colorBrightness(color)
            },
        )
        TextButton(onClick = { onAdvancedColorControlsChange(!showAdvancedColorControls) }) {
            Text(
                stringResource(
                    if (showAdvancedColorControls) {
                        R.string.canvas_hide_advanced_colors
                    } else {
                        R.string.canvas_more_colors
                    },
                ),
            )
        }
        if (showAdvancedColorControls) {
            Text(stringResource(R.string.canvas_color_wheel), style = MaterialTheme.typography.labelLarge)
            ColorWheel(
                selectedColor = selectedPreset.effectiveColor,
                onColorPick = { selectedPreset.color = it },
            )
            Text(
                stringResource(
                    R.string.canvas_brightness_value,
                    (brightness * 100).toInt(),
                ),
                style = MaterialTheme.typography.labelLarge,
            )
            Slider(
                value = brightness,
                onValueChange = {
                    brightness = it
                    selectedPreset.color = changeBrightness(selectedPreset.color, it)
                },
                valueRange = 0.1f..1f,
            )
        }
    }
}

@Composable
private fun ThicknessPresetChip(
    presetSize: Float,
    color: ComposeColor,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val thicknessDescription = stringResource(R.string.canvas_thickness_description, presetSize.toInt())
    FilterChip(
        selected = selected,
        onClick = onClick,
        modifier = Modifier.semantics { contentDescription = thicknessDescription },
        label = {
            ComposeCanvas(modifier = Modifier.size(width = 48.dp, height = 24.dp)) {
                drawLine(
                    color = color,
                    start = androidx.compose.ui.geometry.Offset(2.dp.toPx(), center.y),
                    end = androidx.compose.ui.geometry.Offset(size.width - 2.dp.toPx(), center.y),
                    strokeWidth = fountainPenStatusStrokeWidth(presetSize).toPx(),
                    cap = StrokeCap.Round,
                )
            }
        },
    )
}

private val legacyBrushColorSwatches = listOf(
    ComposeColor.Black,
    ComposeColor.Red,
    ComposeColor(0xFF1976D2),
    ComposeColor(0xFF2E7D32),
    ComposeColor(0xFFF9A825),
    ComposeColor(0xFF6A1B9A),
    ComposeColor(0xFF00897B),
    ComposeColor(0xFF5D4037),
    ComposeColor(0xFF424242),
    ComposeColor(0xFF546E7A),
)

@OptIn(ExperimentalComposeUiApi::class)
private fun createColorWheelBitmap(diameterPx: Int): android.graphics.Bitmap {
    val bitmap = android.graphics.Bitmap.createBitmap(diameterPx, diameterPx, android.graphics.Bitmap.Config.ARGB_8888)
    val pixels = IntArray(diameterPx * diameterPx)
    val radius = diameterPx / 2f
    val center = radius

    for (y in 0 until diameterPx) {
        val dy = y - center
        for (x in 0 until diameterPx) {
            val dx = x - center
            val distance = kotlin.math.sqrt(dx * dx + dy * dy)
            val index = y * diameterPx + x
            pixels[index] = if (distance <= radius) {
                val angle = kotlin.math.atan2(dy.toDouble(), dx.toDouble())
                val hue = ((angle * 180.0 / kotlin.math.PI).toFloat() + 360f) % 360f
                val saturation = (distance / radius).coerceIn(0f, 1f)
                Color.HSVToColor(floatArrayOf(hue, saturation, 1f))
            } else {
                Color.TRANSPARENT
            }
        }
    }

    bitmap.setPixels(pixels, 0, diameterPx, 0, 0, diameterPx, diameterPx)
    return bitmap
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ColorWheel(selectedColor: ComposeColor, onColorPick: (ComposeColor) -> Unit) {
    val density = LocalDensity.current
    val wheelRadius = 80.dp
    val wheelRadiusPx = with(density) { wheelRadius.toPx() }
    val wheelBitmap = remember(wheelRadiusPx) {
        createColorWheelBitmap((wheelRadiusPx * 2f).toInt())
    }

    Box(
        modifier = Modifier
            .size(wheelRadius * 2)
            .background(ComposeColor.White, CircleShape)
            .pointerInteropFilter { event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                        val cx = wheelRadiusPx
                        val cy = wheelRadiusPx
                        val dx = event.x - cx
                        val dy = event.y - cy
                        val distance = kotlin.math.sqrt((dx * dx + dy * dy).toDouble()).toFloat()

                        if (distance <= wheelRadiusPx) {
                            val angle = (kotlin.math.atan2(dy.toDouble(), dx.toDouble()) * 180 / kotlin.math.PI).toFloat()
                            val hue = (angle + 360) % 360
                            val saturation = (distance / wheelRadiusPx).coerceIn(0f, 1f)

                            onColorPick(changeHueSaturation(selectedColor, hue, saturation))
                        }
                        true
                    }

                    else -> false
                }
            }
    ) {
        ComposeCanvas(modifier = Modifier.fillMaxSize()) {
            drawImage(wheelBitmap.asImageBitmap())
            drawCircle(ComposeColor.White, radius = wheelRadiusPx * 0.15f, center = center)
        }
    }
}
