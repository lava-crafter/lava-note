package com.lavacrafter.notes.ui.toolbar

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

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Defaults and bounds for the two independent toolbar sizing controls. */
internal const val DEFAULT_TOOLBAR_SCALE = 0.85f
internal const val DEFAULT_TOOLBAR_ICON_SCALE = 1f
internal const val MIN_TOOLBAR_SCALE = 0.85f
internal const val MAX_TOOLBAR_SCALE = 1.20f
internal const val MIN_TOOLBAR_ICON_SCALE = 0.80f
internal const val MAX_TOOLBAR_ICON_SCALE = 1.25f

/**
 * All physical dimensions used by the canvas toolbar. Structural dimensions depend only on
 * [ToolbarLayoutConfig.toolbarScale]; [nominalIconSize] is intentionally glyph-only.
 */
data class ToolbarMetrics(
    val actionSlotSize: Dp,
    val actionVisualSize: Dp,
    val nominalIconSize: Dp,
    val quickColorHitSize: Dp,
    val quickColorDotSize: Dp,
    val quickColorSelectedDotSize: Dp,
    val quickColorSelectedRingSize: Dp,
    val quickColorSelectedRingBorderWidth: Dp,
    val quickColorSelectedRingPadding: Dp,
    val selectionVisualInset: Dp,
    val statusIndicatorWidth: Dp,
    val statusIndicatorMinThickness: Dp,
    val statusIndicatorMaxThickness: Dp,
    val statusIndicatorBottomInset: Dp,
    val statusIndicatorBorderWidth: Dp,
    val dockedRegionThickness: Dp,
)

/** Resolves dimensions from a sanitized configuration without reading Compose or persistence. */
internal fun resolveToolbarMetrics(config: ToolbarLayoutConfig): ToolbarMetrics {
    val safeConfig = config.sanitized()
    val structure = safeConfig.toolbarScale
    val slot = 48.dp * structure
    val visual = 40.dp * structure
    return ToolbarMetrics(
        actionSlotSize = slot,
        actionVisualSize = visual,
        nominalIconSize = 24.dp * safeConfig.iconScale,
        quickColorHitSize = slot,
        quickColorDotSize = 26.dp * structure,
        quickColorSelectedDotSize = 30.dp * structure,
        quickColorSelectedRingSize = 34.dp * structure,
        quickColorSelectedRingBorderWidth = 2.dp * structure,
        quickColorSelectedRingPadding = 2.dp * structure,
        selectionVisualInset = (slot - visual) / 2,
        statusIndicatorWidth = 22.dp * structure,
        statusIndicatorMinThickness = 3.dp * structure,
        statusIndicatorMaxThickness = 4.dp * structure,
        statusIndicatorBottomInset = 3.dp * structure,
        statusIndicatorBorderWidth = 0.75.dp * structure,
        dockedRegionThickness = 48.dp * structure,
    )
}

/** Bounds a glyph inside its selection visual without affecting its layout slot. */
internal fun ToolbarMetrics.glyphSize(opticalScale: Float = 1f): Dp = minOf(
    nominalIconSize * opticalScale.coerceIn(0.90f, 1.12f),
    actionVisualSize - 4.dp,
)
