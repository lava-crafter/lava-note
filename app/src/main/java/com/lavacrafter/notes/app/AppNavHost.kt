package com.lavacrafter.notes.app

import android.util.Log
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import com.lavacrafter.notes.HomeRoute
import com.lavacrafter.notes.BackupViewModel
import com.lavacrafter.notes.LibraryViewModel
import com.lavacrafter.notes.SettingsScreen
import com.lavacrafter.notes.SettingsViewModel
import com.lavacrafter.notes.workspace.OpenNoteResult
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import com.lavacrafter.notes.workspace.ui.WorkspaceRoute
import com.lavacrafter.notes.workspace.library.WorkspaceLibraryViewModel

@Composable
internal fun AppNavHost(
    navController: NavHostController,
    windowWidthSizeClass: WindowWidthSizeClass,
    settingsViewModel: SettingsViewModel,
    workspaceViewModel: WorkspaceViewModel,
    appContainer: AppContainer,
    onPreviewPathUpdated: (Long, String?) -> Unit,
) {
    val backupViewModel: BackupViewModel = viewModel(factory = appContainer.viewModelFactory)
    NavHost(navController = navController, startDestination = HOME_ROUTE) {
        composable(HOME_ROUTE) {
            val libraryViewModel: LibraryViewModel = viewModel(factory = appContainer.viewModelFactory)
            HomeRoute(
                windowWidthSizeClass = windowWidthSizeClass,
                viewModel = libraryViewModel,
                pdfImportCoordinator = appContainer.libraryPdfImportCoordinator,
                workspaceViewModel = workspaceViewModel,
                onNavigateToWorkspace = { workspaceId ->
                    workspaceViewModel.activateWorkspace(workspaceId)
                    navController.navigate(WORKSPACE_ROUTE) { launchSingleTop = true }
                },
                onNavigateToCanvas = { noteId ->
                    Log.d("LavaNote", "Opening workspace note: $noteId")
                    if (workspaceViewModel.openStandaloneNote(noteId) != OpenNoteResult.MaxDocuments) {
                        navController.navigate(WORKSPACE_ROUTE) { launchSingleTop = true }
                    }
                },
                onNavigateToSettings = { navController.navigate(SETTINGS_ROUTE) },
            )
        }
        composable(SETTINGS_ROUTE) {
            SettingsScreen(
                onNavigateBack = navController::popBackStack,
                viewModel = settingsViewModel,
                backupViewModel = backupViewModel,
                windowWidthSizeClass = windowWidthSizeClass,
            )
        }
        composable(WORKSPACE_ROUTE) {
            val libraryViewModel: WorkspaceLibraryViewModel = viewModel(factory = appContainer.viewModelFactory)
            WorkspaceRoute(
                workspaceViewModel = workspaceViewModel,
                strokeManager = appContainer.strokeManager,
                contentRepository = appContainer.noteContentRepository,
                appPreferences = appContainer.appPreferences,
                noteDao = appContainer.noteDao,
                libraryViewModel = libraryViewModel,
                onPreviewPathUpdated = onPreviewPathUpdated,
                onWorkspaceEmpty = {
                    navController.popBackStack(HOME_ROUTE, inclusive = false)
                },
            )
        }
    }
}

private const val HOME_ROUTE = "home"
private const val SETTINGS_ROUTE = "settings"
private const val WORKSPACE_ROUTE = "workspace"
