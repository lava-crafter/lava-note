package com.lavacrafter.notes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import com.lavacrafter.notes.ui.toolbar.FloatingToolbarSettingsScreen

private enum class SettingsPage { Main, ToolbarCustomization }

@Composable
fun SettingsScreen(
    onNavigateBack: () -> Unit,
    viewModel: SettingsViewModel,
    backupViewModel: BackupViewModel,
    windowWidthSizeClass: WindowWidthSizeClass = WindowWidthSizeClass.Compact,
) {
    var currentPage by remember { mutableStateOf(SettingsPage.Main) }
    if (currentPage == SettingsPage.ToolbarCustomization) {
        FloatingToolbarSettingsScreen(
            onNavigateBack = { currentPage = SettingsPage.Main },
            viewModel = viewModel,
        )
    } else {
        SettingsMainScreen(
            onNavigateBack = onNavigateBack,
            onNavigateToToolbarCustomization = { currentPage = SettingsPage.ToolbarCustomization },
            viewModel = viewModel,
            backupViewModel = backupViewModel,
            windowWidthSizeClass = windowWidthSizeClass,
        )
    }
}
