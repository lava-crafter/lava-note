package com.lavacrafter.notes.app

import android.util.Log
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import com.lavacrafter.notes.HomeScreen
import com.lavacrafter.notes.SettingsScreen
import com.lavacrafter.notes.workspace.OpenNoteResult
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import com.lavacrafter.notes.workspace.ui.WorkspaceScreen

@Composable
internal fun AppNavHost(
    navController: NavHostController,
    windowWidthSizeClass: WindowWidthSizeClass,
    workspaceViewModel: WorkspaceViewModel,
    appContainer: AppContainer,
    onPreviewPathUpdated: (Long, String?) -> Unit,
) {
    NavHost(navController = navController, startDestination = HOME_ROUTE) {
        composable(HOME_ROUTE) {
            HomeScreen(
                windowWidthSizeClass = windowWidthSizeClass,
                onNavigateToCanvas = { noteId ->
                    Log.d("LavaNote", "Opening workspace note: $noteId")
                    if (workspaceViewModel.openNote(noteId) != OpenNoteResult.MaxDocuments) {
                        navController.navigate(WORKSPACE_ROUTE) { launchSingleTop = true }
                    }
                },
                onNavigateToSettings = { navController.navigate(SETTINGS_ROUTE) },
            )
        }
        composable(SETTINGS_ROUTE) {
            SettingsScreen(onNavigateBack = navController::popBackStack)
        }
        composable(WORKSPACE_ROUTE) {
            WorkspaceScreen(
                workspaceViewModel = workspaceViewModel,
                strokeManager = appContainer.strokeManager,
                contentRepository = appContainer.noteContentRepository,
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
