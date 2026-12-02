// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design

import androidx.compose.material3.Typography
import com.lavacrafter.notes.data.UiShapeProfile

data class LavaThemeProfile(
    val shapeProfile: UiShapeProfile,
    val colorStrategy: LavaColorStrategy = LavaColorStrategy.Accent,
    val typography: Typography = LavaTypography.default,
    val motion: LavaMotionSpec = LavaMotion.standard,
)

enum class LavaColorStrategy {
    Accent,
}

fun lavaThemeProfile(shapeProfile: UiShapeProfile): LavaThemeProfile = LavaThemeProfile(
    shapeProfile = shapeProfile,
)
