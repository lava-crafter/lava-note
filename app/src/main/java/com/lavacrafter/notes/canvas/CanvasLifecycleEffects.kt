// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import com.lavacrafter.notes.canvas.history.CanvasHistoryCoordinator
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.canvas.input.CanvasStrokeSession
import androidx.ink.authoring.InProgressStrokesView
import com.lavacrafter.notes.canvas.math.CanvasMathController
import com.lavacrafter.notes.canvas.math.CanvasMathOverlayBridge
import com.lavacrafter.notes.canvas.session.CanvasDocumentLoadCoordinator
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.DocumentSession
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.math.MathEmbedInsertPayload
import com.lavacrafter.notes.ui.system.WindowExperienceController
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.launch

@Composable
internal fun CanvasHistoryRuntimeEffect(
    retainedHistoryCoordinator: CanvasHistoryCoordinator?,
    activeBranchId: String,
    historyRedrawScheduler: HistoryRedrawScheduler,
    runtimeId: Any,
) {
    DisposableEffect(retainedHistoryCoordinator, activeBranchId, historyRedrawScheduler, runtimeId) {
        val coordinator = retainedHistoryCoordinator
        if (coordinator == null) {
            onDispose { }
        } else {
            coordinator.registerRuntime(activeBranchId, runtimeId) {
                historyRedrawScheduler.requestRedraw(
                    reason = "shared-branch-mutation",
                    invalidationScope = HistoryInvalidationScope.Full,
                )
            }
            onDispose { coordinator.unregisterRuntime(activeBranchId, runtimeId) }
        }
    }
}

@Composable
internal fun CanvasStrokeSessionReferenceEffect(
    strokeSessionRef: AtomicReference<CanvasStrokeSession?>,
    strokeSession: CanvasStrokeSession,
    inProgressInkViewProvider: () -> InProgressStrokesView?,
) {
    DisposableEffect(strokeSession) {
        strokeSessionRef.set(strokeSession)
        onDispose {
            strokeSession.discardPendingAndroidxInkCompletion(inProgressInkViewProvider())
            if (strokeSessionRef.get() === strokeSession) {
                strokeSessionRef.set(null)
            }
        }
    }
}

@Stable
internal class CanvasPageDefaultsState(initialDefaults: NotePageDefaults = NotePageDefaults()) {
    var defaults by mutableStateOf(initialDefaults)
}

@Composable
internal fun rememberCanvasPageDefaultsState(
    noteId: Long,
    contentRepository: DocumentSource,
): CanvasPageDefaultsState {
    val state = remember(noteId) { CanvasPageDefaultsState() }
    LaunchedEffect(noteId) {
        state.defaults = contentRepository.loadPageDefaults(noteId)
    }
    return state
}

@Composable
internal fun CanvasWindowExperienceEffect(
    activity: ComponentActivity?,
    manageWindowExperience: Boolean,
) {
    DisposableEffect(activity, manageWindowExperience) {
        if (activity == null || !manageWindowExperience) {
            onDispose { }
        } else {
            val immersiveSession = WindowExperienceController.enterImmersive(activity)
            onDispose {
                immersiveSession.restore()
            }
        }
    }
}

@Composable
internal fun CanvasDocumentLoadEffect(
    noteId: Long,
    activeBranchId: String,
    refreshToken: Int,
    retainedLoadCoordinator: CanvasDocumentLoadCoordinator?,
    loadController: CanvasLoadController,
    loadUiResetController: CanvasLoadUiResetController,
    defaultCanvasPageHeight: Float?,
    clearFinishedStrokeHandoff: () -> Unit,
    refreshMissingPreview: suspend (CanvasLoadResult) -> Unit,
    onLoadingChanged: (Boolean) -> Unit,
    /** Every load result this effect applies, its own or a shared one. */
    onLoaded: (CanvasLoadResult) -> Unit = {},
) {
    LaunchedEffect(noteId, activeBranchId, refreshToken) {
        onLoadingChanged(true)
        try {
            fun resetAfterLoad(loadResult: CanvasLoadResult) {
                onLoaded(loadResult)
                clearFinishedStrokeHandoff()
                loadUiResetController.resetAfterLoad(
                    loadResult = loadResult,
                    defaultCanvasPageHeight = defaultCanvasPageHeight,
                )
            }

            var loadComplete = false
            while (!loadComplete) {
                when (val lease = retainedLoadCoordinator?.acquire(refreshToken)) {
                    is CanvasDocumentLoadCoordinator.Lease.Follower -> {
                        android.util.Log.d("CanvasLoad", "note=$noteId token=$refreshToken lease=follower")
                        when (val result = retainedLoadCoordinator.await(lease)) {
                            is CanvasDocumentLoadCoordinator.AwaitResult.Completed -> {
                                resetAfterLoad(result.loadResult)
                                android.util.Log.d("CanvasLoad", "note=$noteId token=$refreshToken shared-load-complete")
                                loadComplete = true
                            }
                            CanvasDocumentLoadCoordinator.AwaitResult.Retry -> Unit
                            is CanvasDocumentLoadCoordinator.AwaitResult.Failed -> throw result.cause
                        }
                    }
                    is CanvasDocumentLoadCoordinator.Lease.Loaded -> {
                        android.util.Log.d("CanvasLoad", "note=$noteId token=$refreshToken lease=loaded")
                        resetAfterLoad(lease.loadResult)
                        loadComplete = true
                    }
                    is CanvasDocumentLoadCoordinator.Lease.Owner -> {
                        android.util.Log.d("CanvasLoad", "note=$noteId token=$refreshToken lease=owner")
                        try {
                            val loadResult = loadController.loadNote()
                            resetAfterLoad(loadResult)
                            launch { refreshMissingPreview(loadResult) }
                            retainedLoadCoordinator.complete(lease, loadResult)
                            android.util.Log.d("CanvasLoad", "note=$noteId token=$refreshToken owner-load-complete")
                            loadComplete = true
                        } catch (t: Throwable) {
                            retainedLoadCoordinator.fail(lease, t)
                            android.util.Log.w("CanvasLoad", "note=$noteId token=$refreshToken owner-load-failed", t)
                            throw t
                        }
                    }
                    null -> {
                        val loadResult = loadController.loadNote()
                        resetAfterLoad(loadResult)
                        launch { refreshMissingPreview(loadResult) }
                        loadComplete = true
                    }
                }
            }
        } finally {
            onLoadingChanged(false)
        }
    }
}

/** Limits missing or stale preview repair to one real load per branch in the current Canvas session. */
internal class MissingPreviewBackfillSession {
    private val attemptedBranches = mutableSetOf<String>()

    fun shouldRefresh(branchId: String, loadResult: CanvasLoadResult): Boolean =
        loadResult.contentLoaded &&
            (loadResult.previewMissing || loadResult.previewStale) &&
            attemptedBranches.add(branchId)
}

@Composable
internal fun CanvasMathRefreshEffect(
    noteId: Long,
    mathRefreshToken: Long,
    noteLoading: Boolean,
    pendingMathEmbedInsert: MathEmbedInsertPayload?,
    contentRepository: DocumentSource,
    documentState: CanvasDocumentState,
    mathController: CanvasMathController,
    selectedMathWidgetIndex: Int?,
    setSelectedMathWidgetIndex: (Int?) -> Unit,
    onPageBackgroundInvalidated: () -> Unit,
    mathOverlayBridge: CanvasMathOverlayBridge,
    documentSession: DocumentSession? = null,
    /** Waits until this canvas's queued saves are written, so storage is not older than what it shows. */
    awaitPersistence: suspend () -> Unit = {},
) {
    LaunchedEffect(noteId, mathRefreshToken, noteLoading, pendingMathEmbedInsert) {
        if (mathRefreshToken == 0L || noteLoading || pendingMathEmbedInsert != null) {
            return@LaunchedEffect
        }
        awaitPersistence()
        val selectedWidgetIdBeforeRefresh = selectedMathWidgetIndex
            ?.let { index -> mathController.currentMainNoteWidgets().getOrNull(index) }
            ?.id
        val refreshedMathWidgets = try {
            if (documentSession != null) {
                // Pages with unsaved math changes (a drag in progress) are not reloaded.
                val pageIds = documentState.materializedPageIds() - documentState.changedMathPageIds()
                if (pageIds.isEmpty()) return@LaunchedEffect
                val refreshedPages = documentSession.refreshMathWidgets(pageIds)
                refreshedPages.flatMap { it.mathWidgets }.distinctBy { it.id } to refreshedPages
            } else {
                contentRepository.loadMathWidgets(noteId, documentState.activeNoteBranchId) to null
            }
        } catch (t: Throwable) {
            if (t is java.util.concurrent.CancellationException) {
                throw t
            }
            android.util.Log.e("CanvasScreen", "loadMathWidgets failed noteId=$noteId", t)
            null
        }
        if (refreshedMathWidgets != null) {
            val (widgets, refreshedPages) = refreshedMathWidgets
            if (refreshedPages != null) documentState.mergeMathWidgetsFromStorage(refreshedPages)
            else documentState.replaceMathWidgets(widgets)
            setSelectedMathWidgetIndex(
                selectedWidgetIdBeforeRefresh
                    ?.let { widgetId ->
                        mathController.currentMainNoteWidgets()
                            .indexOfFirst { it.id == widgetId }
                            .takeIf { it >= 0 }
                    },
            )
            onPageBackgroundInvalidated()
            mathOverlayBridge.onWidgetsChanged()
        }
    }
}
