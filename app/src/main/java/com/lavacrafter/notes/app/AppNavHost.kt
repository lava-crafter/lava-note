package com.lavacrafter.notes.app

import android.util.Log
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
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
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.workspace.ui.WorkspaceRoute
import com.lavacrafter.notes.workspace.library.WorkspaceLibraryViewModel
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.design.LocalLavaMotion

@Composable
internal fun AppNavHost(
    navController: NavHostController,
    windowClass: LavaWindowClass,
    settingsViewModel: SettingsViewModel,
    workspaceViewModel: WorkspaceViewModel,
    appContainer: AppContainer,
    pendingPlacementNoteIds: Set<Long>,
    onPlaceExternalNote: (Long, Long?) -> Unit,
    onDismissExternalNote: (Long) -> Unit,
    onPreviewPathUpdated: (Long, NotePreviewGenerationResult) -> Unit,
) {
    val backupViewModel: BackupViewModel = viewModel(factory = appContainer.viewModelFactory)
    val motion = LocalLavaMotion.current
    val scope = rememberCoroutineScope()
    NavHost(
        navController = navController,
        startDestination = HOME_ROUTE,
        enterTransition = {
            if (initialState.destination.route == WORKSPACE_ROUTE || targetState.destination.route == WORKSPACE_ROUTE) {
                EnterTransition.None
            } else {
                fadeIn(tween(motion.expressiveMillis)) + slideInHorizontally(
                    animationSpec = tween(motion.expressiveMillis),
                    initialOffsetX = { it / 12 },
                )
            }
        },
        exitTransition = {
            if (initialState.destination.route == WORKSPACE_ROUTE || targetState.destination.route == WORKSPACE_ROUTE) {
                ExitTransition.None
            } else {
                fadeOut(tween(motion.standardMillis)) + slideOutHorizontally(
                    animationSpec = tween(motion.standardMillis),
                    targetOffsetX = { -it / 12 },
                )
            }
        },
        popEnterTransition = {
            if (initialState.destination.route == WORKSPACE_ROUTE || targetState.destination.route == WORKSPACE_ROUTE) {
                EnterTransition.None
            } else {
                fadeIn(tween(motion.standardMillis))
            }
        },
        popExitTransition = {
            if (initialState.destination.route == WORKSPACE_ROUTE || targetState.destination.route == WORKSPACE_ROUTE) {
                ExitTransition.None
            } else {
                fadeOut(tween(motion.standardMillis))
            }
        },
    ) {
        composable(HOME_ROUTE) {
            val libraryViewModel: LibraryViewModel = viewModel(factory = appContainer.viewModelFactory)
            HomeRoute(
                windowClass = windowClass,
                viewModel = libraryViewModel,
                pdfImportCoordinator = appContainer.libraryPdfImportCoordinator,
                workspaceViewModel = workspaceViewModel,
                onNavigateToWorkspace = { workspaceId ->
                    workspaceViewModel.activateWorkspace(workspaceId)
                    navController.navigate(WORKSPACE_ROUTE) { launchSingleTop = true }
                },
                onNavigateToCanvas = { noteId ->
                    Log.d("LavaNote", "Opening workspace note: $noteId")
                    scope.launch {
                        when (workspaceViewModel.openStandaloneNote(noteId)) {
                            OpenNoteResult.Opened, OpenNoteResult.Activated -> navController.navigate(WORKSPACE_ROUTE) { launchSingleTop = true }
                            OpenNoteResult.MaxDocuments, OpenNoteResult.Unavailable -> Unit
                        }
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
                windowClass = windowClass,
            )
        }
        composable(WORKSPACE_ROUTE) {
            val libraryViewModel: WorkspaceLibraryViewModel = viewModel(factory = appContainer.viewModelFactory)
            WorkspaceRoute(
                workspaceViewModel = workspaceViewModel,
                strokeManager = appContainer.strokeManager,
                contentRepository = appContainer.noteContentRepository,
                appPreferences = appContainer.appPreferences,
                brushController = appContainer.canvasBrushController,
                noteDao = appContainer.noteDao,
                libraryViewModel = libraryViewModel,
                onPreviewPathUpdated = onPreviewPathUpdated,
                pendingPlacementNoteIds = pendingPlacementNoteIds,
                onPlaceExternalNote = onPlaceExternalNote,
                onDismissExternalNote = onDismissExternalNote,
                windowClass = windowClass,
                onWorkspaceEmpty = {
                    navController.popBackStack(HOME_ROUTE, inclusive = false)
                },
            )
        }
    }
}

private const val HOME_ROUTE = "home"
private const val SETTINGS_ROUTE = "settings"
internal const val WORKSPACE_ROUTE = "workspace"
