package com.lavacrafter.notes.app

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.lavacrafter.notes.SettingsUiState
import java.util.Locale

private val LightSurface = Color(0xFFF7F7F8)
private val DarkSurface = Color(0xFF1F1F21)

@Composable
internal fun LavaNoteTheme(
    settings: SettingsUiState,
    content: @Composable () -> Unit,
) {
    val accentColor = blueAccentColor(settings.accentColor)
    val colorScheme = if (settings.isDarkMode) {
        buildLavaNoteDarkColorScheme(accentColor)
    } else {
        buildLavaNoteLightColorScheme(accentColor)
    }
    MaterialTheme(colorScheme = colorScheme, content = content)
}

internal fun buildLavaNoteLightColorScheme(accentColor: Color): ColorScheme = lightColorScheme(
    primary = accentColor,
    onPrimary = Color.White,
    primaryContainer = accentOverlay(Color.White, accentColor, 0.18f),
    onPrimaryContainer = accentOverlay(Color.Black, accentColor, 0.32f),
    secondary = accentOverlay(accentColor, Color.Black, 0.08f),
    onSecondary = Color.White,
    secondaryContainer = accentOverlay(Color.White, accentColor, 0.14f),
    onSecondaryContainer = accentOverlay(Color.Black, accentColor, 0.28f),
    tertiary = Color(0xFF0277BD),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFCBEAFF),
    onTertiaryContainer = Color(0xFF001E2B),
    surface = LightSurface,
    onSurface = Color(0xFF171C22),
    surfaceVariant = accentOverlay(LightSurface, accentColor, 0.10f),
    onSurfaceVariant = Color(0xFF414852),
    surfaceTint = accentColor,
    surfaceDim = accentOverlay(LightSurface, Color.Black, 0.05f),
    surfaceBright = Color(0xFFFCFCFD),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = accentOverlay(LightSurface, accentColor, 0.04f),
    surfaceContainer = accentOverlay(LightSurface, accentColor, 0.07f),
    surfaceContainerHigh = accentOverlay(LightSurface, accentColor, 0.10f),
    surfaceContainerHighest = accentOverlay(LightSurface, accentColor, 0.14f),
    background = LightSurface,
    onBackground = Color(0xFF171C22),
    outline = Color(0xFF717985),
    outlineVariant = accentOverlay(Color(0xFFC1C8D2), accentColor, 0.08f),
    inverseSurface = Color(0xFF2C3138),
    inverseOnSurface = Color(0xFFF0F1F5),
    inversePrimary = accentOverlay(accentColor, Color.White, 0.55f),
    scrim = Color.Black,
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
)

internal fun buildLavaNoteDarkColorScheme(accentColor: Color): ColorScheme = darkColorScheme(
    primary = accentColor,
    onPrimary = Color.White,
    primaryContainer = accentOverlay(DarkSurface, accentColor, 0.38f),
    onPrimaryContainer = accentOverlay(Color.White, accentColor, 0.12f),
    secondary = accentOverlay(accentColor, Color.White, 0.28f),
    onSecondary = Color(0xFF002F4A),
    secondaryContainer = accentOverlay(DarkSurface, accentColor, 0.25f),
    onSecondaryContainer = accentOverlay(Color.White, accentColor, 0.10f),
    tertiary = Color(0xFF81D4FA),
    onTertiary = Color(0xFF003547),
    tertiaryContainer = Color(0xFF0B4054),
    onTertiaryContainer = Color(0xFFCBEAFF),
    surface = DarkSurface,
    onSurface = Color(0xFFE6E8EC),
    surfaceVariant = accentOverlay(DarkSurface, accentColor, 0.08f),
    onSurfaceVariant = Color(0xFFC1C7D0),
    surfaceTint = accentColor,
    surfaceDim = Color(0xFF1B1B1D),
    surfaceBright = accentOverlay(DarkSurface, accentColor, 0.16f),
    surfaceContainerLowest = Color(0xFF19191B),
    surfaceContainerLow = accentOverlay(DarkSurface, accentColor, 0.04f),
    surfaceContainer = accentOverlay(DarkSurface, accentColor, 0.07f),
    surfaceContainerHigh = accentOverlay(DarkSurface, accentColor, 0.11f),
    surfaceContainerHighest = accentOverlay(DarkSurface, accentColor, 0.15f),
    background = DarkSurface,
    onBackground = Color(0xFFE6E8EC),
    outline = Color(0xFF8A929E),
    outlineVariant = accentOverlay(Color(0xFF3D4652), accentColor, 0.08f),
    inverseSurface = Color(0xFFE6E8EC),
    inverseOnSurface = Color(0xFF25272B),
    inversePrimary = accentOverlay(accentColor, Color.Black, 0.10f),
    scrim = Color.Black,
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
)

internal fun accentOverlay(
    base: Color,
    accent: Color,
    amount: Float,
): Color = lerp(base, accent, amount.coerceIn(0f, 1f))

internal fun blueAccentColor(value: String): Color = Color(
    android.graphics.Color.parseColor(normalizeBlueAccent(value)),
)

internal fun normalizeBlueAccent(value: String): String = when (value.uppercase(Locale.ROOT)) {
    "#1976D2", "#42A5F5", "#3F51B5", "#0097A7", "#0D47A1" -> value
    else -> "#1976D2"
}
