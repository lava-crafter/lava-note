package com.lavacrafter.notes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.BackHandler
import com.lavacrafter.notes.ui.toolbar.FloatingToolbarSettingsScreen
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass

private enum class SettingsPage { Main, ToolbarCustomization, AdvancedPressure }

@Composable
fun SettingsScreen(
    onNavigateBack: () -> Unit,
    viewModel: SettingsViewModel,
    backupViewModel: BackupViewModel,
    windowClass: LavaWindowClass = LavaWindowClass.Compact,
) {
    var currentPage by rememberSaveable { mutableStateOf(SettingsPage.Main) }
    BackHandler(enabled = currentPage != SettingsPage.Main) { currentPage = SettingsPage.Main }
    when (currentPage) {
        SettingsPage.AdvancedPressure -> AdvancedPressureSettingsScreen(
            onNavigateBack = { currentPage = SettingsPage.Main },
            viewModel = viewModel,
        )
        SettingsPage.ToolbarCustomization -> {
            FloatingToolbarSettingsScreen(
                onNavigateBack = { currentPage = SettingsPage.Main },
                viewModel = viewModel,
                windowClass = windowClass,
            )
        }
        SettingsPage.Main -> {
            SettingsMainScreen(
                onNavigateBack = onNavigateBack,
                onNavigateToToolbarCustomization = { currentPage = SettingsPage.ToolbarCustomization },
                viewModel = viewModel,
                backupViewModel = backupViewModel,
                windowClass = windowClass,
                onNavigateToAdvancedPressure = { currentPage = SettingsPage.AdvancedPressure },
            )
        }
    }
}
