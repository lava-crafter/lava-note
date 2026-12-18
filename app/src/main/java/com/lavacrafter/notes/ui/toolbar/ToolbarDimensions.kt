// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.toolbar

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
    /** Space between groups of actions; no divider is drawn in it. */
    val groupGap: Dp,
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
        groupGap = 8.dp * structure,
    )
}

/** Bounds a glyph inside its selection visual without affecting its layout slot. */
internal fun ToolbarMetrics.glyphSize(opticalScale: Float = 1f): Dp = minOf(
    nominalIconSize * opticalScale.coerceIn(0.90f, 1.12f),
    actionVisualSize - 4.dp,
)
