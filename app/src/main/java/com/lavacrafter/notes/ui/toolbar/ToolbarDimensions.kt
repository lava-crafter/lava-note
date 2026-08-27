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

import androidx.compose.ui.unit.dp

/** Shared physical dimensions for the canvas drawing toolbar. */
internal const val ToolbarScale = 0.85f
internal val ToolbarActionHitSize = 48.dp * ToolbarScale
internal val ToolbarActionVisualSize = 36.dp * ToolbarScale
internal val ToolbarActionIconSize = 20.dp * ToolbarScale
internal val ToolbarQuickColorHitSize = 48.dp * ToolbarScale
internal val ToolbarQuickColorDotSize = 24.dp * ToolbarScale
internal val ToolbarQuickColorSelectedDotSize = 28.dp * ToolbarScale
internal val ToolbarQuickColorSelectedRingSize = 32.dp * ToolbarScale
internal val ToolbarQuickColorSelectedRingBorderWidth = 2.dp * ToolbarScale
internal val ToolbarQuickColorSelectedRingPadding = 2.dp * ToolbarScale
internal val ToolbarSelectionVisualInset = (ToolbarActionHitSize - ToolbarActionVisualSize) / 2
internal val ToolbarStatusIndicatorWidth = 22.dp * ToolbarScale
internal val ToolbarStatusIndicatorMinThickness = 3.dp * ToolbarScale
internal val ToolbarStatusIndicatorMaxThickness = 4.dp * ToolbarScale
internal val ToolbarStatusIndicatorBottomInset = 3.dp * ToolbarScale
internal val ToolbarStatusIndicatorBorderWidth = 0.75.dp * ToolbarScale
internal val ToolbarDockedRegionThickness = 48.dp * ToolbarScale
