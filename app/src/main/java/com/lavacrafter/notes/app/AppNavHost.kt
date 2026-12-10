// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import android.util.Log
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.NavType
import androidx.navigation.navArgument
import com.lavacrafter.notes.tasks.TasksViewModel
import com.lavacrafter.notes.tasks.ui.TasksRoute
import com.lavacrafter.notes.references.libraryTargetOpeners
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
    taskShortcutRequests: kotlinx.coroutines.flow.Flow<com.lavacrafter.notes.tasks.shortcuts.TaskOpenRequest> = kotlinx.coroutines.flow.emptyFlow(),
) {
    val backupViewModel: BackupViewModel = viewModel(factory = appContainer.viewModelFactory)
    val scope = rememberCoroutineScope()
    val editors = remember { com.lavacrafter.notes.tasks.shortcuts.TaskShortcutEditors() }
    var shortcutRequest by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(taskShortcutRequests) {
        taskShortcutRequests.collect { request ->
            editors.flush()
            shortcutRequest++
            navController.navigate(TASKS_ROUTE) { launchSingleTop = true }
            navController.currentBackStackEntry?.savedStateHandle?.let { handle ->
                // The task first: the board reacts to the request number.
                handle["task.shortcut.taskId"] = request.taskId
                handle["task.shortcut.request"] = shortcutRequest
            }
        }
    }
    CompositionLocalProvider(com.lavacrafter.notes.tasks.shortcuts.LocalTaskShortcutEditors provides editors) {
    LavaNavHost(navController) {
        composable(HOME_ROUTE) {
            val libraryViewModel: LibraryViewModel = viewModel(factory = appContainer.viewModelFactory)
            HomeRoute(
                windowClass = windowClass,
                viewModel = libraryViewModel,
                pdfImportCoordinator = appContainer.libraryPdfImportCoordinator,
                stagePdfImportPreview = appContainer.noteContentRepository::stagePdfImportPreview,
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
                onNavigateToTasks = { navController.navigate(TASKS_ROUTE) { launchSingleTop = true } },
            )
        }
        composable(TASKS_ROUTE) { entry ->
            val request by entry.savedStateHandle.getStateFlow("task.shortcut.request", 0L).collectAsState()
            val requestTaskId by entry.savedStateHandle.getStateFlow<String?>("task.shortcut.taskId", null).collectAsState()
            val tasksViewModel: TasksViewModel = viewModel(factory = appContainer.viewModelFactory)
            val openers = libraryTargetOpeners(appContainer.targetResolvers, appContainer.noteDao, workspaceViewModel,
                showWorkspace = { navController.navigate(WORKSPACE_ROUTE) { launchSingleTop = true } },
                showFolder = { id -> navController.navigate("task-folder/$id") { launchSingleTop = true } })
            TasksRoute(tasksViewModel, appContainer.viewModelFactory, windowClass,
                onBack = { navController.popBackStack() }, onOpenTarget = { openers.open(it.identity) }, shortcutRequest = request,
                shortcutTaskId = requestTaskId)
        }
        composable("task-folder/{folderId}", arguments = listOf(navArgument("folderId") { type = NavType.LongType })) { entry ->
            val libraryViewModel: LibraryViewModel = viewModel(factory = appContainer.viewModelFactory)
            HomeRoute(
                windowClass = windowClass, viewModel = libraryViewModel,
                initialFolderId = entry.arguments?.getLong("folderId"),
                onInitialFolderBack = { navController.popBackStack() },
                pdfImportCoordinator = appContainer.libraryPdfImportCoordinator,
                stagePdfImportPreview = appContainer.noteContentRepository::stagePdfImportPreview,
                workspaceViewModel = workspaceViewModel,
                onNavigateToWorkspace = { workspaceId ->
                    workspaceViewModel.activateWorkspace(workspaceId)
                    navController.navigate(WORKSPACE_ROUTE) { launchSingleTop = true }
                },
                onNavigateToCanvas = { id -> scope.launch {
                    when (workspaceViewModel.openStandaloneNote(id)) {
                        OpenNoteResult.Opened, OpenNoteResult.Activated -> navController.navigate(WORKSPACE_ROUTE) { launchSingleTop = true }
                        else -> Unit
                    }
                } },
                onNavigateToSettings = { navController.navigate(SETTINGS_ROUTE) },
                onNavigateToTasks = {
                    if (!navController.popBackStack(TASKS_ROUTE, inclusive = false))
                        navController.navigate(TASKS_ROUTE) { launchSingleTop = true }
                },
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
            val taskOpeners = libraryTargetOpeners(appContainer.targetResolvers, appContainer.noteDao, workspaceViewModel,
                showWorkspace = {}, showFolder = { id -> navController.navigate("task-folder/$id") { launchSingleTop = true } })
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
                taskFactory = appContainer.viewModelFactory,
                onOpenTaskTarget = { taskOpeners.open(it.identity) },
                onOpenTaskReference = { taskOpeners.open(it) },
                onWorkspaceEmpty = {
                    returnFromWorkspace(navController)
                },
            )
        }
    }
    }
}

internal const val HOME_ROUTE = "home"
private const val SETTINGS_ROUTE = "settings"
internal const val WORKSPACE_ROUTE = "workspace"
internal const val TASKS_ROUTE = "tasks"

/** Empty workspaces unwind one source entry, including Tasks or its folder browser. */
internal fun returnFromWorkspace(navController: NavHostController) {
    if (navController.currentDestination?.route != WORKSPACE_ROUTE) return
    if (!navController.popBackStack()) navController.navigate(HOME_ROUTE) { launchSingleTop = true }
}

/** The app's NavHost with its transitions; the workspace never animates. */
@Composable
internal fun LavaNavHost(navController: NavHostController, builder: NavGraphBuilder.() -> Unit) {
    val motion = LocalLavaMotion.current
    val popEnterTransition: AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = {
        if (initialState.destination.route == WORKSPACE_ROUTE || targetState.destination.route == WORKSPACE_ROUTE) {
            EnterTransition.None
        } else {
            fadeIn(tween(motion.standardMillis))
        }
    }
    val popExitTransition: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
        if (initialState.destination.route == WORKSPACE_ROUTE || targetState.destination.route == WORKSPACE_ROUTE) {
            ExitTransition.None
        } else {
            fadeOut(tween(motion.standardMillis))
        }
    }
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
        popEnterTransition = popEnterTransition,
        popExitTransition = popExitTransition,
        // These don't inherit the pop transitions: the library's default shrinks the screen.
        predictivePopEnterTransition = { popEnterTransition() },
        predictivePopExitTransition = { popExitTransition() },
        builder = builder,
    )
}
