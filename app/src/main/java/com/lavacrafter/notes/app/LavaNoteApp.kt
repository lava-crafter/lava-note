// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lavacrafter.notes.PdfImportPreviewScreen
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsViewModel
import com.lavacrafter.notes.data.UnsavedStrokesException
import com.lavacrafter.notes.library.ExternalPdfPlacementResult
import com.lavacrafter.notes.workspace.WorkspaceEvent
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun LavaNoteApp(
    appContainer: AppContainer,
    windowClass: LavaWindowClass,
    externalPdfOpenRequests: Flow<ExternalPdfOpenRequest>,
    initialExternalPdfOpenInProgress: Boolean = false,
    taskShortcutRequests: Flow<com.lavacrafter.notes.tasks.shortcuts.TaskOpenRequest> = kotlinx.coroutines.flow.emptyFlow(),
) {
    val settingsViewModel: SettingsViewModel = viewModel(factory = appContainer.viewModelFactory)
    val settingsState by settingsViewModel.uiState.collectAsState()
    val workspaceViewModel: WorkspaceViewModel = viewModel(factory = appContainer.viewModelFactory)
    val externalPdfSessionViewModel: ExternalPdfOpenSessionViewModel = viewModel()
    val pendingPlacementNoteIds by externalPdfSessionViewModel.pendingPlacementNoteIds.collectAsState()
    // The start destination comes from the "default home" setting, read once per session. After
    // process death it is restored with the navigation and nothing waits for the setting.
    var startTopLevel by rememberSaveable { mutableStateOf<TopLevel?>(null) }
    LaunchedEffect(Unit) {
        if (startTopLevel == null) {
            startTopLevel = try {
                appContainer.appPreferences.homeLanding.first().startTopLevel()
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                TopLevel.Home
            }
        }
    }
    val start = startTopLevel
    if (start == null) {
        // Shortcuts and opened PDFs wait in their channels until the navigation exists.
        LavaNoteTheme(settingsState) { Surface(Modifier.fillMaxSize()) {} }
        return
    }
    val navigator = rememberAppNavigator(start)
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var externalPdfImportInProgress by remember {
        mutableStateOf(initialExternalPdfOpenInProgress)
    }
    val externalPdfImportingDescription = stringResource(R.string.external_pdf_importing)
    val externalPdfImportFailedMessage = stringResource(R.string.external_pdf_import_failed)
    val externalPdfMaxDocumentsMessage = stringResource(R.string.external_pdf_max_documents)
    val externalPdfPlacementFailedMessage = stringResource(R.string.external_pdf_placement_failed)
    val unavailableNoteMessage = stringResource(R.string.workspace_note_unavailable)
    val operationFailedMessage = stringResource(R.string.home_operation_failed)

    LaunchedEffect(workspaceViewModel) {
        workspaceViewModel.events.collect { event ->
            when (event) {
                WorkspaceEvent.MaxDocuments -> {
                    snackbarHostState.showSnackbar("最多只能打开 5 个笔记")
                }
                WorkspaceEvent.NoteUnavailable -> snackbarHostState.showSnackbar(unavailableNoteMessage)
                WorkspaceEvent.RenameFailed -> snackbarHostState.showSnackbar(operationFailedMessage)
            }
        }
    }

    val interruptedMessage = stringResource(R.string.workspace_interrupted)
    val interruptedReopen = stringResource(R.string.workspace_interrupted_reopen)
    val lifecycleOwner = LocalLifecycleOwner.current
    val windowInfo = LocalWindowInfo.current
    val accessibilityManager = LocalAccessibilityManager.current
    LaunchedEffect(workspaceViewModel, lifecycleOwner) {
        // Out of sight its time would run out, which counts as a no. It is asked again on the return.
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            workspaceViewModel.interruptedWorkspaces.first { it.isNotEmpty() }
            val reopen = snackbarHostState.ask(
                question = interruptedMessage,
                yes = interruptedReopen,
                timeoutMs = accessibilityManager?.calculateRecommendedTimeoutMillis(QUESTION_TIMEOUT_MS, containsText = true, containsControls = true) ?: QUESTION_TIMEOUT_MS,
                // Under a dialog it cannot be seen or answered.
                inView = { windowInfo.isWindowFocused },
            )
            workspaceViewModel.resolveInterrupted(reopen)
        }
    }
    LaunchedEffect(workspaceViewModel) {
        workspaceViewModel.reopened.collect { reopened ->
            if (!reopened) return@collect
            workspaceViewModel.reopenedShown()
            navigator.open(AppKey.Workspace)
        }
    }

    // A PDF opened from another app goes to the page-selection screen first; its chosen pages
    // become a note in Lost+found. Cancelling there creates nothing.
    val externalPdfPreview: PdfImportPreviewViewModel = viewModel(
        key = "pdf-import-preview-external",
        factory = PdfImportPreviewViewModel.factory(appContainer.noteContentRepository::stagePdfImportPreview),
    )
    val externalPdfPreviewState by externalPdfPreview.state.collectAsState()
    LaunchedEffect(externalPdfOpenRequests, externalPdfPreview) {
        externalPdfOpenRequests.collect { request ->
            externalPdfPreview.open(listOf(request.uri))
            // The preview screen shows its own progress from here.
            externalPdfImportInProgress = false
        }
    }
    fun importExternalPdfPages() {
        val choice = externalPdfPreview.take() ?: return
        externalPdfImportInProgress = true
        scope.launch {
            val outcome = try {
                handleExternalPdfOpenRequest(
                    importToLostAndFound = {
                        appContainer.externalPdfOpenCoordinator.importToLostAndFound(choice.preview, choice.sourcePageIndexes)
                    },
                    openStandaloneNote = { noteId ->
                        workspaceViewModel.openStandaloneNote(
                            noteId = noteId,
                            notifyOnMaxDocuments = false,
                        )
                    },
                    navigateToWorkspace = {
                        navigator.open(AppKey.Workspace)
                    },
                )
            } finally {
                choice.preview.close()
                externalPdfImportInProgress = false
            }
            when (outcome) {
                is ExternalPdfOpenOutcome.Opened -> {
                    externalPdfSessionViewModel.markPendingPlacement(outcome.noteId)
                }
                is ExternalPdfOpenOutcome.RetainedInLostAndFound -> {
                    externalPdfSessionViewModel.markPendingPlacement(outcome.noteId)
                    snackbarHostState.showSnackbar(externalPdfMaxDocumentsMessage)
                }
                is ExternalPdfOpenOutcome.ImportFailed -> {
                    snackbarHostState.showSnackbar(externalPdfImportFailedMessage)
                }
            }
        }
    }

    val noticeClearance = remember { BottomNoticeClearance() }
    // Where the bottom of the window is, for keeping the notices clear of a sheet.
    var rootBottomInWindow by remember { mutableFloatStateOf(0f) }
    LavaNoteTheme(settingsState) {
        Box(Modifier.fillMaxSize().onGloballyPositioned { rootBottomInWindow = it.boundsInWindow().bottom }) {
            CompositionLocalProvider(LocalBottomNoticeClearance provides noticeClearance) {
                AppNavigationChrome(navigator, windowClass) {
                    AppNavHost(
                        navigator = navigator,
                        windowClass = windowClass,
                        settingsViewModel = settingsViewModel,
                        workspaceViewModel = workspaceViewModel,
                        appContainer = appContainer,
                        pendingPlacementNoteIds = pendingPlacementNoteIds,
                        taskShortcutRequests = taskShortcutRequests,
                        onPlaceExternalNote = { noteId, folderId ->
                            scope.launch {
                                when (appContainer.externalPdfOpenCoordinator.moveToFolder(noteId, folderId)) {
                                    ExternalPdfPlacementResult.Moved -> {
                                        externalPdfSessionViewModel.markPlaced(noteId)
                                    }
                                    ExternalPdfPlacementResult.NoteNotFound,
                                    is ExternalPdfPlacementResult.Failure,
                                    -> snackbarHostState.showSnackbar(externalPdfPlacementFailedMessage)
                                }
                            }
                        },
                        onDismissExternalNote = externalPdfSessionViewModel::markDismissed,
                        onPreviewPathUpdated = { noteId, previewResult ->
                            scope.launch { appContainer.publishPreview(noteId, previewResult) }
                        },
                    )
                }
            }
            // Messages at the bottom stay above the bottom navigation bar while it shows.
            val bottomBarPadding = if (
                appNavigationForm(windowClass) == AppNavigationForm.BAR && showsAppNavigation(navigator.current)
            ) AppNavigationBarHeight else 0.dp
            if (externalPdfPreviewState != PdfImportPreviewUiState.Idle) {
                PdfImportPreviewScreen(
                    state = externalPdfPreviewState,
                    importing = externalPdfImportInProgress,
                    onTogglePage = externalPdfPreview::toggle,
                    onSelectAll = externalPdfPreview::selectAll,
                    onSelectNone = externalPdfPreview::selectNone,
                    onImport = ::importExternalPdfPages,
                    onSkip = externalPdfPreview::skip,
                    onCancel = externalPdfPreview::cancelAll,
                )
            }
            if (externalPdfImportInProgress) {
                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        .semantics { contentDescription = externalPdfImportingDescription },
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator()
                        Text(externalPdfImportingDescription)
                    }
                }
            }
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.BottomStart).navigationBarsPadding().padding(bottom = bottomBarPadding),
            )
            val unsavedNotes by appContainer.noteContentRepository.notesWithUnsavedStrokes.collectAsState()
            val repairedNotes by appContainer.noteContentRepository.notesRepairedWithLosses.collectAsState()
            val repairedTitles by produceState(emptyList<String>(), repairedNotes) {
                value = repairedNotes.mapNotNull { appContainer.libraryRepository.noteTitle(it) }
            }
            val navigationBars = WindowInsets.navigationBars
            val statusBars = WindowInsets.statusBars
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        layout(placeable.width, placeable.height) {
                            // Rise above an open sheet, keeping the same gap as from the window's edge.
                            val gap = 16.dp.toPx()
                            val lift = noticeClearance.sheetTopInWindow?.invoke()?.let { sheetTop ->
                                noticeLift(
                                    noticeTop = rootBottomInWindow - placeable.height + gap,
                                    noticeBottom = rootBottomInWindow - navigationBars.getBottom(this@layout) -
                                        bottomBarPadding.toPx() - gap,
                                    sheetTop = sheetTop,
                                    gap = gap,
                                    minTop = statusBars.getTop(this@layout).toFloat(),
                                )
                            } ?: 0f
                            placeable.place(0, -lift.roundToInt())
                        }
                    }
                    .navigationBarsPadding()
                    .padding(bottom = bottomBarPadding)
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (repairedNotes.isNotEmpty() && repairedTitles.isNotEmpty()) {
                    RepairLossesNotice(
                        titles = repairedTitles,
                        onDismiss = { appContainer.noteContentRepository.acknowledgeRepairLosses(repairedNotes) },
                    )
                }
                if (unsavedNotes.isNotEmpty()) {
                    UnsavedStrokesNotice(
                        onRetry = {
                            unsavedNotes.forEach { noteId ->
                                scope.launch {
                                    try {
                                        appContainer.noteContentRepository.retryUnsavedStrokes(noteId)
                                    } catch (_: UnsavedStrokesException) {
                                        // The notice stays.
                                    }
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}
