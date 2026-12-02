// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import androidx.compose.runtime.Composable
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.ui.design.LavaTheme
import com.lavacrafter.notes.ui.design.lavaColorScheme
import com.lavacrafter.notes.ui.design.lavaThemeProfile

@Composable
internal fun LavaNoteTheme(
    settings: SettingsUiState,
    content: @Composable () -> Unit,
) {
    LavaTheme(
        colorScheme = lavaColorScheme(
            isDarkMode = settings.isDarkMode,
            accentValue = settings.accentColor,
        ),
        profile = lavaThemeProfile(settings.uiShapeProfile),
        content = content,
    )
}
