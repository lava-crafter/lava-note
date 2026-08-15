package com.lavacrafter.notes.ui.design

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider

@Composable
fun LavaTheme(
    colorScheme: ColorScheme,
    profile: LavaThemeProfile,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalLavaMotion provides profile.motion) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = profile.typography,
            shapes = LavaShapes.forProfile(profile.shapeProfile),
            content = content,
        )
    }
}
