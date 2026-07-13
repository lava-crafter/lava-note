package com.lavacrafter.notes.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.lavacrafter.notes.SettingsUiState

@Composable
internal fun LavaNoteTheme(
    settings: SettingsUiState,
    content: @Composable () -> Unit,
) {
    val accentColor = Color(android.graphics.Color.parseColor(settings.accentColor))
    val colorScheme = if (settings.isDarkMode) {
        darkColorScheme(
            primary = accentColor,
            primaryContainer = Color(0xFF0D47A1),
            onPrimaryContainer = Color(0xFFD6E4FF),
            secondary = Color(0xFF90CAF9),
            secondaryContainer = Color(0xFF153E5C),
            tertiary = Color(0xFF81D4FA),
            tertiaryContainer = Color(0xFF0B4054),
            surface = Color(0xFF1F1F21),
            surfaceVariant = Color(0xFF2A2A2D),
            background = Color(0xFF1F1F21),
        )
    } else {
        lightColorScheme(
            primary = accentColor,
            primaryContainer = Color(0xFFD6E4FF),
            onPrimaryContainer = Color(0xFF001B3F),
            secondary = Color(0xFF1976D2),
            secondaryContainer = Color(0xFFD7E9FF),
            tertiary = Color(0xFF0277BD),
            tertiaryContainer = Color(0xFFCBEAFF),
            surface = Color(0xFFF7F7F8),
            surfaceVariant = Color(0xFFE5EFFA),
            background = Color(0xFFF7F7F8),
        )
    }
    MaterialTheme(colorScheme = colorScheme, content = content)
}
