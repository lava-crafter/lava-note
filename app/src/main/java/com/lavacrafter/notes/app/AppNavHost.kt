// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import android.util.Log
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.scene.Scene
import androidx.navigation3.ui.NavDisplay
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import com.lavacrafter.notes.tasks.TasksViewModel
import com.lavacrafter.notes.tasks.ui.TasksRoute
import com.lavacrafter.notes.references.libraryTargetOpeners
import com.lavacrafter.notes.HomeRoute
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.library.LibraryRoot
import com.lavacrafter.notes.BackupViewModel
import com.lavacrafter.notes.LibraryViewModel
import com.lavacrafter.notes.SettingsPage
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
 * The app's destinations: one Navigation 3 back stack per top-level destination (see [AppNavigator]).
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
    SideEffect { navigator.onWorkspaceDropped = workspaceViewModel::closeAllWorkspacesAfterViewportFlush }
    val editors = remember { com.lavacrafter.notes.tasks.shortcuts.TaskShortcutEditors() }
    LaunchedEffect(taskShortcutRequests) {
        taskShortcutRequests.collect { request ->
            editors.flush()
            navigator.openTasks(request)
        }
    }
    val openWorkspace: (com.lavacrafter.notes.workspace.WorkspaceId) -> Unit = { workspaceId ->
        workspaceViewModel.activateWorkspace(workspaceId)
        navigator.open(AppKey.Workspace)
    }
    val startOpeningNote: (Long) -> Job = { noteId ->
        Log.d("LavaNote", "Opening workspace note: $noteId")
        scope.launch {
            when (workspaceViewModel.openStandaloneNote(noteId)) {
                OpenNoteResult.Opened, OpenNoteResult.Activated -> navigator.open(AppKey.Workspace)
                OpenNoteResult.MaxDocuments, OpenNoteResult.Unavailable -> Unit
            }
        }
    }
    val openNote: (Long) -> Unit = { startOpeningNote(it) }
    val openNewNote: suspend (Long) -> Unit = { startOpeningNote(it).join() }
    // Below 600dp the bottom bar has no room for settings; the top-level screens show it at their top end.
    val openSettings: (() -> Unit)? = if (appNavigationForm(windowClass) == AppNavigationForm.BAR) {
        { navigator.selectTab(TopLevel.Settings) }
    } else {
        null
    }
    CompositionLocalProvider(com.lavacrafter.notes.tasks.shortcuts.LocalTaskShortcutEditors provides editors) {
    LavaNavDisplay(
        allKeys = navigator.allKeys,
        shownKeys = navigator.displayed,
        onBack = navigator::back,
        entryProvider = entryProvider {
        entry<AppKey.Recent>(metadata = topLevelRoot(TopLevel.Recent)) { key ->
            RegisterEntryOwner(entryOwners, key)
            val libraryViewModel: LibraryViewModel = viewModel(factory = appContainer.viewModelFactory.libraryFactory(LibraryRoot.Recent))
            HomeRoute(
                windowClass = windowClass,
                viewModel = libraryViewModel,
                pdfImportCoordinator = appContainer.libraryPdfImportCoordinator,
                stagePdfImportPreview = appContainer.noteContentRepository::stagePdfImportPreview,
                workspaceViewModel = workspaceViewModel,
                onNavigateToWorkspace = openWorkspace,
                onNavigateToCanvas = openNote,
                onOpenNewNote = openNewNote,
                showFolderPane = false,
                rootTag = AutomationTags.recentRoot,
                onOpenSettings = openSettings,
                onShowInHome = { folderId, noteId -> navigator.showInHome(PlaceInHome(folderId, noteId)) },
            )
        }
        entry<AppKey.Home>(metadata = topLevelRoot(TopLevel.Home)) { key ->
            RegisterEntryOwner(entryOwners, key)
            val libraryViewModel: LibraryViewModel = viewModel(factory = appContainer.viewModelFactory.libraryFactory(LibraryRoot.Home))
            ResetWhenReselected(navigator, TopLevel.Home) { libraryViewModel.returnToRoot() }
            LaunchedEffect(navigator, navigator.placeForHome) {
                navigator.takePlaceForHome()?.let { libraryViewModel.showInFolder(it.folderId, it.noteId) }
            }
            HomeRoute(
                windowClass = windowClass,
                viewModel = libraryViewModel,
                pdfImportCoordinator = appContainer.libraryPdfImportCoordinator,
                stagePdfImportPreview = appContainer.noteContentRepository::stagePdfImportPreview,
                workspaceViewModel = workspaceViewModel,
                onNavigateToWorkspace = openWorkspace,
                onNavigateToCanvas = openNote,
                onOpenNewNote = openNewNote,
                onOpenSettings = openSettings,
            )
        }
        entry<AppKey.Tasks>(metadata = topLevelRoot(TopLevel.Tasks)) { key ->
            RegisterEntryOwner(entryOwners, key)
            val delivery = navigator.shortcutDelivery
            val tasksViewModel: TasksViewModel = viewModel(factory = appContainer.viewModelFactory)
            val openers = libraryTargetOpeners(appContainer.targetResolvers, appContainer.noteDao, workspaceViewModel,
                showWorkspace = { navigator.open(AppKey.Workspace) },
                showFolder = { id -> navigator.open(AppKey.TaskFolder(id)) })
            val guard = remember { LeaveGuardSlot(navigator, TopLevel.Tasks) }
            TasksRoute(tasksViewModel, appContainer.viewModelFactory, windowClass,
                onBack = navigator::back, onOpenTarget = { openers.open(it.identity) },
                shortcutRequest = delivery?.request ?: 0L, shortcutTaskId = delivery?.taskId,
                onOpenSettings = openSettings, onLeaveGuard = guard::set)
        }
        entry<AppKey.TaskFolder> { key ->
            RegisterEntryOwner(entryOwners, key)
            val libraryViewModel: LibraryViewModel =
                viewModel(factory = appContainer.viewModelFactory.libraryFactory(LibraryRoot.Folder(key.folderId)))
            ResetWhenReopened(navigator, key) { libraryViewModel.selectFolder(key.folderId) }
            HomeRoute(
                windowClass = windowClass, viewModel = libraryViewModel,
                initialFolderId = key.folderId,
                onInitialFolderBack = navigator::back,
                pdfImportCoordinator = appContainer.libraryPdfImportCoordinator,
                stagePdfImportPreview = appContainer.noteContentRepository::stagePdfImportPreview,
                workspaceViewModel = workspaceViewModel,
                onNavigateToWorkspace = openWorkspace,
                onNavigateToCanvas = openNote,
                onOpenNewNote = openNewNote,
            )
        }
        entry<AppKey.Settings>(metadata = topLevelRoot(TopLevel.Settings)) { key ->
            RegisterEntryOwner(entryOwners, key)
            val page = rememberSaveable { mutableStateOf(SettingsPage.Main) }
            ResetWhenReselected(navigator, TopLevel.Settings) { page.value = SettingsPage.Main }
            SettingsScreen(
                page = page,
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

/** Hands a screen's leave guard to the navigator and takes it back, only its own, when the screen leaves. */
private class LeaveGuardSlot(private val navigator: AppNavigator, private val tab: TopLevel) {
    private var registered: LeaveGuard? = null

    fun set(guard: LeaveGuard?) {
        registered?.let { navigator.clearLeaveGuard(tab, it) }
        registered = guard
        guard?.let { navigator.setLeaveGuard(tab, it) }
    }
}

/** Runs [reset] once each time [tab] is selected again while shown, so its screen goes back to its start. */
@Composable
internal fun ResetWhenReselected(navigator: AppNavigator, tab: TopLevel, reset: () -> Unit) {
    val reselected = navigator.isReselected(tab)
    val currentReset by rememberUpdatedState(reset)
    LaunchedEffect(navigator, tab, reselected) {
        if (reselected && navigator.takeReselected(tab)) currentReset()
    }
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

/**
 * How long the outgoing top-level screen stays opaque under the incoming one: past the end of the
 * default effects spring, which settles in under 200 ms.
 */
private const val TopLevelFadeHoldMillis = 300

/** Marks the root entry of a top-level destination; the value names the destination. */
private object TopLevelRootKey : NavMetadataKey<Any>

/** Metadata for the root entry of the top-level destination [tab]. */
internal fun topLevelRoot(tab: Any): Map<String, Any> = metadata { put(TopLevelRootKey, tab) }

private fun Scene<*>.animates(): Boolean = metadata[NoTransitionKey] != true

/**
 * The top-level destination a scene belongs to: the last root entry at or below it. The display
 * shows the start destination's stack and then the current one's, so that is the current one.
 */
private fun Scene<*>.topLevel(): Any? =
    (previousEntries + entries).lastOrNull { it.metadata[TopLevelRootKey] != null }?.metadata?.get(TopLevelRootKey)

/**
 * The app's NavDisplay with its transitions. [allKeys] are the keys of every back stack, each once;
 * [shownKeys] the ones on display, a subset. Every key in [allKeys] keeps its entry's saved state
 * and view model store, also while it is not shown, so a back stack that is switched away keeps
 * its state and a key moved from one stack to another keeps it too.
 *
 * Switching between top-level destinations (root entries marked with [topLevelRoot]) fades without
 * sliding. A destination marked [WithoutTransition] never animates, in either direction.
 */
@Composable
internal fun <T : Any> LavaNavDisplay(
    allKeys: List<T>,
    shownKeys: List<T>,
    onBack: () -> Unit,
    entryDecorators: List<NavEntryDecorator<T>> = listOf(
        rememberSaveableStateHolderNavEntryDecorator(),
        rememberViewModelStoreNavEntryDecorator(),
    ),
    entryProvider: (T) -> NavEntry<T>,
) {
    val decorated = rememberDecoratedNavEntries(allKeys, entryDecorators, entryProvider)
    // The decorated entries come in the order of their keys.
    val byKey = remember(allKeys, decorated) { allKeys.zip(decorated).toMap() }
    val entries = shownKeys.map { key -> checkNotNull(byKey[key]) { "$key is shown but on no back stack" } }

    val motion = LocalLavaMotion.current
    val still = EnterTransition.None togetherWith ExitTransition.None
    val fade = fadeIn(motion.defaultEffects()) togetherWith fadeOut(motion.fastEffects())
    // Between top-level destinations only the upper screen fades and the lower one stays opaque.
    // With both half transparent the window shows through, which is a flash on every switch.
    // NavDisplay puts the incoming screen on top, except on a pop, where it goes below.
    val fadeOver = fadeIn(motion.defaultEffects()) togetherWith fadeOut(snap(delayMillis = TopLevelFadeHoldMillis))
    val fadeAway = EnterTransition.None togetherWith fadeOut(motion.defaultEffects())
    fun AnimatedContentTransitionScope<out Scene<T>>.animated() = initialState.animates() && targetState.animates()
    fun AnimatedContentTransitionScope<out Scene<T>>.switchesTopLevel() = initialState.topLevel() != targetState.topLevel()
    val pop: AnimatedContentTransitionScope<Scene<T>>.() -> ContentTransform = {
        when {
            !animated() -> still
            switchesTopLevel() -> fadeAway
            else -> fade
        }
    }
    NavDisplay(
        entries = entries,
        onBack = onBack,
        transitionSpec = {
            when {
                !animated() -> still
                switchesTopLevel() -> fadeOver
                else -> fadeIn(motion.defaultEffects()) + slideInHorizontally(
                    animationSpec = motion.defaultSpatial(),
                    initialOffsetX = { it / 12 },
                ) togetherWith fadeOut(motion.fastEffects()) + slideOutHorizontally(
                    animationSpec = motion.fastSpatial(),
                    targetOffsetX = { -it / 12 },
                )
            }
        },
        popTransitionSpec = pop,
        // Not the library's default, which shrinks the screen: a back gesture looks like back.
        predictivePopTransitionSpec = { pop() },
    )
}
