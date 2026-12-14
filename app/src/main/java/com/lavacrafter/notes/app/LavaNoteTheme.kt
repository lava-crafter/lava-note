// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.data.ThemeMode
import com.lavacrafter.notes.ui.design.LavaTheme
import com.lavacrafter.notes.ui.design.lavaColorScheme
import com.lavacrafter.notes.ui.design.lavaThemeProfile

@Composable
internal fun LavaNoteTheme(
    settings: SettingsUiState,
    content: @Composable () -> Unit,
) {
    val isDark = settings.themeMode.isDark(isSystemInDarkTheme())
    val colorScheme = lavaColorScheme(isDark = isDark, family = settings.colorFamily)
    SystemBarAppearance(isDark, colorScheme)
    LavaTheme(
        colorScheme = colorScheme,
        profile = lavaThemeProfile(settings.uiShapeProfile),
        content = content,
    )
}

internal fun ThemeMode.isDark(systemIsDark: Boolean): Boolean = when (this) {
    ThemeMode.SYSTEM -> systemIsDark
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

/**
 * Keeps the status and navigation bar icons readable on the app's own background. The window
 * theme follows the system's night mode, so without this a light app on a dark system (or the
 * reverse) gets icons in the background's color. Before API 35 the bars are not drawn over by the
 * app but painted in the window theme's colors, which also follow the system, so they take the
 * app's colors here too; from API 35 the app draws behind them and those colors are ignored.
 */
@Composable
private fun SystemBarAppearance(isDark: Boolean, colorScheme: ColorScheme) {
    val view = LocalView.current
    if (view.isInEditMode) return
    val statusBarColor = colorScheme.surfaceContainer.toArgb()
    val navigationBarColor = colorScheme.background.toArgb()
    SideEffect {
        val window = view.context.findActivity()?.window ?: return@SideEffect
        if (Build.VERSION.SDK_INT < 35) {
            @Suppress("DEPRECATION")
            window.statusBarColor = statusBarColor
            @Suppress("DEPRECATION")
            window.navigationBarColor = navigationBarColor
        }
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
