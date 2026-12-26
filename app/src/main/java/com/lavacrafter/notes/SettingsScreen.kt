// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.BackHandler
import com.lavacrafter.notes.ui.toolbar.FloatingToolbarSettingsScreen
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass

internal enum class SettingsPage { Main, ToolbarCustomization, Licenses }

@Composable
internal fun SettingsScreen(
    onNavigateBack: () -> Unit,
    viewModel: SettingsViewModel,
    backupViewModel: BackupViewModel,
    windowClass: LavaWindowClass = LavaWindowClass.Compact,
    page: MutableState<SettingsPage> = rememberSaveable { mutableStateOf(SettingsPage.Main) },
) {
    var currentPage by page
    BackHandler(enabled = currentPage != SettingsPage.Main) { currentPage = SettingsPage.Main }
    when (currentPage) {
        SettingsPage.ToolbarCustomization -> {
            FloatingToolbarSettingsScreen(
                onNavigateBack = { currentPage = SettingsPage.Main },
                viewModel = viewModel,
                windowClass = windowClass,
            )
        }
        SettingsPage.Licenses -> LicensesScreen(onNavigateBack = { currentPage = SettingsPage.Main })
        SettingsPage.Main -> {
            SettingsMainScreen(
                onNavigateBack = onNavigateBack,
                onNavigateToToolbarCustomization = { currentPage = SettingsPage.ToolbarCustomization },
                onNavigateToLicenses = { currentPage = SettingsPage.Licenses },
                viewModel = viewModel,
                backupViewModel = backupViewModel,
                windowClass = windowClass,
            )
        }
    }
}
