package com.lavacrafter.notes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.lavacrafter.notes.ui.toolbar.FloatingToolbarSettingsScreen
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass

private enum class SettingsPage { Main, ToolbarCustomization }

@Composable
fun SettingsScreen(
    onNavigateBack: () -> Unit,
    viewModel: SettingsViewModel,
    backupViewModel: BackupViewModel,
    windowClass: LavaWindowClass = LavaWindowClass.Compact,
) {
    var currentPage by remember { mutableStateOf(SettingsPage.Main) }
    if (currentPage == SettingsPage.ToolbarCustomization) {
        FloatingToolbarSettingsScreen(
            onNavigateBack = { currentPage = SettingsPage.Main },
            viewModel = viewModel,
            windowClass = windowClass,
        )
    } else {
        SettingsMainScreen(
            onNavigateBack = onNavigateBack,
            onNavigateToToolbarCustomization = { currentPage = SettingsPage.ToolbarCustomization },
            viewModel = viewModel,
            backupViewModel = backupViewModel,
            windowClass = windowClass,
        )
    }
}
