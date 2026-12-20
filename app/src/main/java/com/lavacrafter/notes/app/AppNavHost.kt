// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import android.util.Log
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavMetadataKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.get
import androidx.navigation3.runtime.metadata
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.scene.Scene
import androidx.navigation3.ui.NavDisplay
import kotlinx.coroutines.launch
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

/**
 * The app's root destinations on one Navigation 3 back stack.
 *
 * [entryOwners] is for tests only: when given, each destination puts its view model store owner
 * there, so a test can reach the view models of a destination that is not on screen.
 */
@Composable
internal fun AppNavHost(
    navigator: AppNavigator,
    windowClass: LavaWindowClass,
    settingsViewModel: SettingsViewModel,
    workspaceViewModel: WorkspaceViewModel,
    appContainer: AppContainer,
    pendingPlacementNoteIds: Set<Long>,
    onPlaceExternalNote: (Long, Long?) -> Unit,
    onDismissExternalNote: (Long) -> Unit,
    onPreviewPathUpdated: (Long, NotePreviewGenerationResult) -> Unit,
    taskShortcutRequests: kotlinx.coroutines.flow.Flow<com.lavacrafter.notes.tasks.shortcuts.TaskOpenRequest> = kotlinx.coroutines.flow.emptyFlow(),
    entryOwners: MutableMap<AppKey, ViewModelStoreOwner>? = null,
) {
    val backupViewModel: BackupViewModel = viewModel(factory = appContainer.viewModelFactory)
    val scope = rememberCoroutineScope()
    val editors = remember { com.lavacrafter.notes.tasks.shortcuts.TaskShortcutEditors() }
    LaunchedEffect(taskShortcutRequests) {
        taskShortcutRequests.collect { request ->
            editors.flush()
            navigator.openTasks(request)
        }
    }
    CompositionLocalProvider(com.lavacrafter.notes.tasks.shortcuts.LocalTaskShortcutEditors provides editors) {
    LavaNavDisplay(
        backStack = navigator.backStack,
        onBack = navigator::back,
        entryProvider = entryProvider {
        entry<AppKey.Home> { key ->
            RegisterEntryOwner(entryOwners, key)
            val libraryViewModel: LibraryViewModel = viewModel(factory = appContainer.viewModelFactory)
            HomeRoute(
                windowClass = windowClass,
                viewModel = libraryViewModel,
                pdfImportCoordinator = appContainer.libraryPdfImportCoordinator,
                stagePdfImportPreview = appContainer.noteContentRepository::stagePdfImportPreview,
                workspaceViewModel = workspaceViewModel,
                onNavigateToWorkspace = { workspaceId ->
                    workspaceViewModel.activateWorkspace(workspaceId)
                    navigator.open(AppKey.Workspace)
                },
                onNavigateToCanvas = { noteId ->
                    Log.d("LavaNote", "Opening workspace note: $noteId")
                    scope.launch {
                        when (workspaceViewModel.openStandaloneNote(noteId)) {
                            OpenNoteResult.Opened, OpenNoteResult.Activated -> navigator.open(AppKey.Workspace)
                            OpenNoteResult.MaxDocuments, OpenNoteResult.Unavailable -> Unit
                        }
                    }
                },
                onNavigateToSettings = { navigator.open(AppKey.Settings) },
                onNavigateToTasks = { navigator.open(AppKey.Tasks) },
            )
        }
        entry<AppKey.Tasks> { key ->
            RegisterEntryOwner(entryOwners, key)
            val delivery = navigator.shortcutDelivery
            val tasksViewModel: TasksViewModel = viewModel(factory = appContainer.viewModelFactory)
            val openers = libraryTargetOpeners(appContainer.targetResolvers, appContainer.noteDao, workspaceViewModel,
                showWorkspace = { navigator.open(AppKey.Workspace) },
                showFolder = { id -> navigator.open(AppKey.TaskFolder(id)) })
            TasksRoute(tasksViewModel, appContainer.viewModelFactory, windowClass,
                onBack = navigator::back, onOpenTarget = { openers.open(it.identity) },
                shortcutRequest = delivery?.request ?: 0L, shortcutTaskId = delivery?.taskId)
        }
        entry<AppKey.TaskFolder> { key ->
            RegisterEntryOwner(entryOwners, key)
            val libraryViewModel: LibraryViewModel = viewModel(factory = appContainer.viewModelFactory)
            ResetWhenReopened(navigator, key) { libraryViewModel.selectFolder(key.folderId) }
            HomeRoute(
                windowClass = windowClass, viewModel = libraryViewModel,
                initialFolderId = key.folderId,
                onInitialFolderBack = navigator::back,
                pdfImportCoordinator = appContainer.libraryPdfImportCoordinator,
                stagePdfImportPreview = appContainer.noteContentRepository::stagePdfImportPreview,
                workspaceViewModel = workspaceViewModel,
                onNavigateToWorkspace = { workspaceId ->
                    workspaceViewModel.activateWorkspace(workspaceId)
                    navigator.open(AppKey.Workspace)
                },
                onNavigateToCanvas = { id -> scope.launch {
                    when (workspaceViewModel.openStandaloneNote(id)) {
                        OpenNoteResult.Opened, OpenNoteResult.Activated -> navigator.open(AppKey.Workspace)
                        else -> Unit
                    }
                } },
                onNavigateToSettings = { navigator.open(AppKey.Settings) },
                onNavigateToTasks = {
                    if (!navigator.popTo(AppKey.Tasks)) navigator.open(AppKey.Tasks)
                },
            )
        }
        entry<AppKey.Settings> { key ->
            RegisterEntryOwner(entryOwners, key)
            SettingsScreen(
                onNavigateBack = navigator::back,
                viewModel = settingsViewModel,
                backupViewModel = backupViewModel,
                windowClass = windowClass,
            )
        }
        entry<AppKey.Workspace>(metadata = WithoutTransition) { key ->
            RegisterEntryOwner(entryOwners, key)
            val libraryViewModel: WorkspaceLibraryViewModel = viewModel(factory = appContainer.viewModelFactory)
            val taskOpeners = libraryTargetOpeners(appContainer.targetResolvers, appContainer.noteDao, workspaceViewModel,
                showWorkspace = {}, showFolder = { id -> navigator.open(AppKey.TaskFolder(id)) })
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
                onWorkspaceEmpty = navigator::returnFromWorkspace,
            )
        }
        },
    )
    }
}

@Composable
private fun RegisterEntryOwner(entryOwners: MutableMap<AppKey, ViewModelStoreOwner>?, key: AppKey) {
    if (entryOwners == null) return
    val owner = checkNotNull(LocalViewModelStoreOwner.current) { "No view model store owner for $key" }
    SideEffect { entryOwners[key] = owner }
}

/**
 * Runs [reset] once each time [key] is opened again from lower on the back stack, so a task folder
 * shows the folder it was opened for, not the subfolder it was left in. Returning to it with back
 * keeps its place. Keyed on the mark itself, so it also runs when the screen never left composition.
 */
@Composable
internal fun ResetWhenReopened(navigator: AppNavigator, key: AppKey.TaskFolder, reset: () -> Unit) {
    val reopened = navigator.isReopened(key)
    val currentReset by rememberUpdatedState(reset)
    LaunchedEffect(navigator, key, reopened) {
        if (reopened && navigator.takeReopened(key)) currentReset()
    }
}

/** Marks a destination that switches in and out without animation, as the workspace does. */
private object NoTransitionKey : NavMetadataKey<Boolean>

/** Metadata for a destination that never animates: the workspace. */
internal val WithoutTransition: Map<String, Any> = metadata { put(NoTransitionKey, true) }

private fun Scene<*>.animates(): Boolean = metadata[NoTransitionKey] != true

/**
 * The app's NavDisplay with its transitions; a destination marked [WithoutTransition] never
 * animates, in either direction. Each entry gets its own saved state and view model store.
 */
@Composable
internal fun <T : Any> LavaNavDisplay(
    backStack: List<T>,
    onBack: () -> Unit,
    entryDecorators: List<NavEntryDecorator<T>> = listOf(
        rememberSaveableStateHolderNavEntryDecorator(),
        rememberViewModelStoreNavEntryDecorator(),
    ),
    entryProvider: (T) -> NavEntry<T>,
) {
    val motion = LocalLavaMotion.current
    val still = EnterTransition.None togetherWith ExitTransition.None
    fun AnimatedContentTransitionScope<out Scene<T>>.animated() = initialState.animates() && targetState.animates()
    val pop: AnimatedContentTransitionScope<Scene<T>>.() -> ContentTransform = {
        if (animated()) fadeIn(motion.defaultEffects()) togetherWith fadeOut(motion.fastEffects()) else still
    }
    NavDisplay(
        backStack = backStack,
        onBack = onBack,
        entryDecorators = entryDecorators,
        transitionSpec = {
            if (animated()) {
                fadeIn(motion.defaultEffects()) + slideInHorizontally(
                    animationSpec = motion.defaultSpatial(),
                    initialOffsetX = { it / 12 },
                ) togetherWith fadeOut(motion.fastEffects()) + slideOutHorizontally(
                    animationSpec = motion.fastSpatial(),
                    targetOffsetX = { -it / 12 },
                )
            } else {
                still
            }
        },
        popTransitionSpec = pop,
        // Not the library's default, which shrinks the screen: a back gesture looks like back.
        predictivePopTransitionSpec = { pop() },
        entryProvider = entryProvider,
    )
}
