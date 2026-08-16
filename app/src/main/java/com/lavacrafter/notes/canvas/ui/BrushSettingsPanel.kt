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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lavacrafter.notes.canvas.tools.BrushPresetId
import com.lavacrafter.notes.canvas.tools.BrushPresetState
import com.lavacrafter.notes.canvas.tools.label
import com.lavacrafter.notes.canvas.tools.subtitle
import com.lavacrafter.notes.canvas.tools.supportsOpacity
import com.lavacrafter.notes.model.ToolType

@Composable
private fun BrushPresetChip(
    preset: BrushPresetState,
    selected: Boolean,
    onClick: () -> Unit
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        label = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(preset.name ?: preset.kind.label())
                Text(preset.kind.subtitle(), style = MaterialTheme.typography.labelSmall)
            }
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
                    Box(
                        modifier = Modifier
                            .size(24.dp)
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
    onClose: () -> Unit
) {
    val configuration = LocalConfiguration.current
    val panelMaxWidth = (configuration.screenWidthDp.dp - 32.dp).coerceIn(280.dp, 760.dp)
    val panelMaxHeight = (configuration.screenHeightDp.dp * 0.72f).coerceAtLeast(320.dp)
    val useStackedLayout = panelMaxWidth < 420.dp
    val presets = when (toolType) {
        ToolType.PEN -> penPresets
        ToolType.HIGHLIGHTER -> highlighterPresets
        ToolType.ERASER, ToolType.LASSO, ToolType.SHAPES -> emptyList()
    }
    val selectedPreset = when (toolType) {
        ToolType.PEN -> penPresets.firstOrNull { it.id == selectedPenPresetId } ?: penPresets.first()
        ToolType.HIGHLIGHTER -> highlighterPresets.firstOrNull { it.id == selectedHighlighterPresetId } ?: highlighterPresets.first()
        ToolType.ERASER, ToolType.LASSO, ToolType.SHAPES -> penPresets.first()
    }
    val title = when (toolType) {
        ToolType.PEN -> "钢笔设置"
        ToolType.HIGHLIGHTER -> "荧光笔设置"
        ToolType.ERASER -> "橡皮擦设置"
        ToolType.LASSO -> "选择设置"
        ToolType.SHAPES -> "图形设置"
    }

    Column(
        modifier = Modifier
            .width(panelMaxWidth)
            .heightIn(max = panelMaxHeight)
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = onClose) {
                Text("完成")
            }
        }
        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
        if (useStackedLayout) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("笔刷", fontSize = 12.sp, modifier = Modifier.weight(1f))
                        if (toolType == ToolType.PEN) TextButton(onClick = onAddPenPreset) { Text("新增") }
                    }
                    presets.forEach { preset ->
                        BrushPresetChip(
                            preset = preset,
                            selected = preset.id == selectedPreset.id,
                            onClick = {
                                when (toolType) {
                                    ToolType.PEN -> onSelectedPenPresetIdChange(preset.id)
                                    ToolType.HIGHLIGHTER -> onSelectedHighlighterPresetIdChange(preset.id)
                                    ToolType.ERASER, ToolType.LASSO, ToolType.SHAPES -> Unit
                                }
                            }
                        )
                    }
                }
                Column {
                    Text(selectedPreset.name ?: selectedPreset.kind.label(), style = MaterialTheme.typography.titleSmall)
                    Text(selectedPreset.kind.subtitle(), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (toolType == ToolType.PEN && penPresets.size > 1) {
                        TextButton(onClick = { onDeletePenPreset(selectedPreset.id) }) { Text("删除") }
                    }
                    Spacer(modifier = Modifier.height(10.dp))

                    Text("常用颜色", fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(6.dp))
                    BrushColorSwatches(
                        colors = selectedPreset.paletteColors,
                        selectedColor = selectedPreset.color,
                        onColorPick = selectedPreset::selectPaletteColor
                    )

                    Spacer(modifier = Modifier.height(10.dp))
                    Text("调色盘", fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(6.dp))
                    ColorWheel(
                        selectedColor = selectedPreset.effectiveColor,
                        onColorPick = selectedPreset::updatePaletteBaseColor
                    )

                    Spacer(modifier = Modifier.height(10.dp))
                    Text("明暗: ${(selectedPreset.paletteBrightness * 100).toInt()}%", fontSize = 12.sp)
                    Slider(
                        value = selectedPreset.paletteBrightness,
                        onValueChange = { selectedPreset.updatePaletteBrightness(it) },
                        valueRange = 0.1f..1f
                    )

                    Spacer(modifier = Modifier.height(6.dp))
                    Text("粗细: ${selectedPreset.size.toInt()}", fontSize = 12.sp)
                    Slider(
                        value = selectedPreset.size,
                        onValueChange = { selectedPreset.size = it },
                        valueRange = when (toolType) {
                            ToolType.PEN -> 1f..30f
                            ToolType.HIGHLIGHTER -> 10f..80f
                            ToolType.ERASER, ToolType.LASSO, ToolType.SHAPES -> 1f..30f
                        }
                    )

                    if (selectedPreset.kind.supportsOpacity()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            when (toolType) {
                                ToolType.PEN -> "透明度: ${(selectedPreset.alpha * 100).toInt()}%"
                                ToolType.HIGHLIGHTER -> "透明度: ${(selectedPreset.alpha * 100).toInt()}%"
                                ToolType.ERASER, ToolType.LASSO, ToolType.SHAPES -> "透明度"
                            },
                            fontSize = 12.sp
                        )
                        Slider(
                            value = selectedPreset.alpha,
                            onValueChange = { selectedPreset.alpha = it },
                            valueRange = 0.1f..1f
                        )
                    }
                }
            }
        } else {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Column(modifier = Modifier.width(156.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("笔刷", fontSize = 12.sp, modifier = Modifier.weight(1f))
                        if (toolType == ToolType.PEN) TextButton(onClick = onAddPenPreset) { Text("新增") }
                    }
                    presets.forEach { preset ->
                        BrushPresetChip(
                            preset = preset,
                            selected = preset.id == selectedPreset.id,
                            onClick = {
                                when (toolType) {
                                    ToolType.PEN -> onSelectedPenPresetIdChange(preset.id)
                                    ToolType.HIGHLIGHTER -> onSelectedHighlighterPresetIdChange(preset.id)
                                    ToolType.ERASER, ToolType.LASSO, ToolType.SHAPES -> Unit
                                }
                            }
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(selectedPreset.name ?: selectedPreset.kind.label(), style = MaterialTheme.typography.titleSmall)
                    Text(selectedPreset.kind.subtitle(), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (toolType == ToolType.PEN && penPresets.size > 1) {
                        TextButton(onClick = { onDeletePenPreset(selectedPreset.id) }) { Text("删除") }
                    }
                    Spacer(modifier = Modifier.height(10.dp))

                    Text("常用颜色", fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(6.dp))
                    BrushColorSwatches(
                        colors = selectedPreset.paletteColors,
                        selectedColor = selectedPreset.color,
                        onColorPick = selectedPreset::selectPaletteColor
                    )

                    Spacer(modifier = Modifier.height(10.dp))
                    Text("调色盘", fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(6.dp))
                    ColorWheel(
                        selectedColor = selectedPreset.effectiveColor,
                        onColorPick = selectedPreset::updatePaletteBaseColor
                    )

                    Spacer(modifier = Modifier.height(10.dp))
                    Text("明暗: ${(selectedPreset.paletteBrightness * 100).toInt()}%", fontSize = 12.sp)
                    Slider(
                        value = selectedPreset.paletteBrightness,
                        onValueChange = { selectedPreset.updatePaletteBrightness(it) },
                        valueRange = 0.1f..1f
                    )

                    Spacer(modifier = Modifier.height(6.dp))
                    Text("粗细: ${selectedPreset.size.toInt()}", fontSize = 12.sp)
                    Slider(
                        value = selectedPreset.size,
                        onValueChange = { selectedPreset.size = it },
                        valueRange = when (toolType) {
                            ToolType.PEN -> 1f..30f
                            ToolType.HIGHLIGHTER -> 10f..80f
                            ToolType.ERASER, ToolType.LASSO, ToolType.SHAPES -> 1f..30f
                        }
                    )

                    if (selectedPreset.kind.supportsOpacity()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            when (toolType) {
                                ToolType.PEN -> "透明度: ${(selectedPreset.alpha * 100).toInt()}%"
                                ToolType.HIGHLIGHTER -> "透明度: ${(selectedPreset.alpha * 100).toInt()}%"
                                ToolType.ERASER, ToolType.LASSO, ToolType.SHAPES -> "透明度"
                            },
                            fontSize = 12.sp
                        )
                        Slider(
                            value = selectedPreset.alpha,
                            onValueChange = { selectedPreset.alpha = it },
                            valueRange = 0.1f..1f
                        )
                    }
                }
            }
        }
    }
}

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

                            val hsv = FloatArray(3)
                            Color.colorToHSV(selectedColor.toArgb(), hsv)
                            hsv[0] = hue
                            hsv[1] = saturation

                            onColorPick(ComposeColor(Color.HSVToColor(hsv)))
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
