// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider

@Composable
fun LavaTheme(
    colorScheme: ColorScheme,
    profile: LavaThemeProfile,
    content: @Composable () -> Unit,
) {
    val motion = LavaMotion.schemeFor(profile.shapeProfile)
    CompositionLocalProvider(LocalLavaMotion provides motion) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            typography = profile.typography,
            shapes = LavaShapes.forProfile(profile.shapeProfile),
            motionScheme = motion.material,
            content = content,
        )
    }
}
