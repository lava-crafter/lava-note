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
    val accentColor = Color(android.graphics.Color.parseColor(normalizeBlueAccent(settings.accentColor)))
    val colorScheme = if (settings.isDarkMode) {
        darkColorScheme(
            primary = accentColor,
            onPrimary = Color.White,
            primaryContainer = Color(0xFF0D47A1),
            onPrimaryContainer = Color(0xFFD6E4FF),
            secondary = Color(0xFF90CAF9),
            onSecondary = Color(0xFF002F4A),
            secondaryContainer = Color(0xFF153E5C),
            onSecondaryContainer = Color(0xFFD7E9FF),
            tertiary = Color(0xFF81D4FA),
            onTertiary = Color(0xFF003547),
            tertiaryContainer = Color(0xFF0B4054),
            onTertiaryContainer = Color(0xFFCBEAFF),
            surface = Color(0xFF1F1F21),
            onSurface = Color(0xFFE6E8EC),
            surfaceVariant = Color(0xFF2A2A2D),
            onSurfaceVariant = Color(0xFFC1C7D0),
            surfaceTint = accentColor,
            background = Color(0xFF1F1F21),
            onBackground = Color(0xFFE6E8EC),
            outline = Color(0xFF8A929E),
            outlineVariant = Color(0xFF3D4652),
            inverseSurface = Color(0xFFE6E8EC),
            inverseOnSurface = Color(0xFF25272B),
            inversePrimary = Color(0xFF0D5FC2),
            scrim = Color.Black,
            error = Color(0xFFFFB4AB),
            onError = Color(0xFF690005),
            errorContainer = Color(0xFF93000A),
            onErrorContainer = Color(0xFFFFDAD6),
        )
    } else {
        lightColorScheme(
            primary = accentColor,
            onPrimary = Color.White,
            primaryContainer = Color(0xFFD6E4FF),
            onPrimaryContainer = Color(0xFF001B3F),
            secondary = Color(0xFF1976D2),
            onSecondary = Color.White,
            secondaryContainer = Color(0xFFD7E9FF),
            onSecondaryContainer = Color(0xFF071F33),
            tertiary = Color(0xFF0277BD),
            onTertiary = Color.White,
            tertiaryContainer = Color(0xFFCBEAFF),
            onTertiaryContainer = Color(0xFF001E2B),
            surface = Color(0xFFF7F7F8),
            onSurface = Color(0xFF171C22),
            surfaceVariant = Color(0xFFE5EFFA),
            onSurfaceVariant = Color(0xFF414852),
            surfaceTint = accentColor,
            background = Color(0xFFF7F7F8),
            onBackground = Color(0xFF171C22),
            outline = Color(0xFF717985),
            outlineVariant = Color(0xFFC1C8D2),
            inverseSurface = Color(0xFF2C3138),
            inverseOnSurface = Color(0xFFF0F1F5),
            inversePrimary = Color(0xFFA8C7FA),
            scrim = Color.Black,
            error = Color(0xFFBA1A1A),
            onError = Color.White,
            errorContainer = Color(0xFFFFDAD6),
            onErrorContainer = Color(0xFF410002),
        )
    }
    MaterialTheme(colorScheme = colorScheme, content = content)
}

private fun normalizeBlueAccent(value: String): String = when (value.uppercase()) {
    "#1976D2", "#42A5F5", "#3F51B5", "#0097A7", "#0D47A1" -> value
    else -> "#1976D2"
}
