package com.lavacrafter.notes.ui.design

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable

@Composable
fun LavaTheme(
    colorScheme: ColorScheme,
    profile: LavaThemeProfile,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = colorScheme,
        typography = profile.typography,
        shapes = LavaShapes.forProfile(profile.shapeProfile),
        content = content,
    )
}
