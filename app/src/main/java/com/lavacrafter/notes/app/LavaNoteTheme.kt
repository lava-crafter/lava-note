// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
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
    SystemBarAppearance(isDark)
    LavaTheme(
        colorScheme = lavaColorScheme(isDark = isDark, family = settings.colorFamily),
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
 * reverse) gets icons in the background's color.
 */
@Composable
private fun SystemBarAppearance(isDark: Boolean) {
    val view = LocalView.current
    if (view.isInEditMode) return
    SideEffect {
        val window = view.context.findActivity()?.window ?: return@SideEffect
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
