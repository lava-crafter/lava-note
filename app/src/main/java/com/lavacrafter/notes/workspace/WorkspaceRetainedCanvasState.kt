// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.canvas.CanvasDocumentState
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.session.CanvasDocumentLoadCoordinator
import com.lavacrafter.notes.canvas.history.CanvasHistoryCoordinator
import com.lavacrafter.notes.canvas.history.CanvasHistoryState
import com.lavacrafter.notes.data.NoteBranchMeta
import com.lavacrafter.notes.data.DocumentSession
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.canvas.session.DocumentLoadState
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.lavacrafter.notes.canvas.viewport.PreciseViewportPosition
import com.lavacrafter.notes.math.MathCircleSettingsDraft
import com.lavacrafter.notes.math.MathEditorDraft
import com.lavacrafter.notes.math.MathEditorRequest
import com.lavacrafter.notes.math.MathFunctionSettingsDraft
import com.lavacrafter.notes.math.MathLineSettingsDraft
import com.lavacrafter.notes.math.MathPaneViewportState
import com.lavacrafter.notes.math.MathPointSettingsDraft
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWorkspaceEditorSession

/** Logical state retained by the Activity ViewModel; it deliberately owns no View. */
internal enum class WorkspaceDocumentSessionStatus { Active, Idle, Evicting, Unloaded }

internal enum class WorkspaceDocumentPinReason {
    ActivePane,
    Writing,
    Selection,
    DirtyJournal,
    UndoRedo,
    ExportJob,
    LoadJob,
}

internal data class WorkspaceDocumentRuntimeHooks(
    val flushJournalBarrier: suspend () -> Unit,
    val cancelLoadsAndPrefetch: () -> Unit = {},
    val closeRuntimeResources: () -> Unit = {},
    val pinReasons: () -> Set<WorkspaceDocumentPinReason> = { emptySet() },
)

internal class WorkspaceRetainedDocumentState {
    private val branchDocumentStates = mutableMapOf<String, CanvasDocumentState>()
    private val branchLoadCoordinators = mutableMapOf<String, CanvasDocumentLoadCoordinator>()
    private val branchHistories = mutableMapOf<String, CanvasHistoryState>()
    private val mathWorkspaceSessions = mutableMapOf<Pair<Long, Long>, MathWorkspaceEditorSession>()
    private val branchDocumentSessions = mutableMapOf<String, DocumentSession>()
    private val runtimeHooks = mutableMapOf<Any, WorkspaceDocumentRuntimeHooks>()
    private val evictionMutex = Mutex()
    var status: WorkspaceDocumentSessionStatus = WorkspaceDocumentSessionStatus.Unloaded
        private set
    var lastAccessSequence: Long = 0L
        private set
    val historyCoordinator = CanvasHistoryCoordinator()

    fun branchDocumentState(branchId: String): CanvasDocumentState =
        branchDocumentStates.getOrPut(branchId) { CanvasDocumentState(branchId) }.also {
            if (status == WorkspaceDocumentSessionStatus.Unloaded) status = WorkspaceDocumentSessionStatus.Idle
        }

    fun updateBranchMetadata(branches: List<NoteBranchMeta>) {
        branchDocumentStates.values.forEach { it.updateNoteBranches(branches) }
    }

    fun loadCoordinator(branchId: String): CanvasDocumentLoadCoordinator =
        branchLoadCoordinators.getOrPut(branchId) { CanvasDocumentLoadCoordinator() }

    fun historyState(branchId: String): CanvasHistoryState =
        branchHistories.getOrPut(branchId) {
            historyCoordinator.register(branchId, CanvasHistoryState())
        }

    fun mathWorkspaceSession(workspaceId: Long, pageId: Long): MathWorkspaceEditorSession =
        mathWorkspaceSessions.getOrPut(workspaceId to pageId) { MathWorkspaceEditorSession() }

    fun documentSession(noteId: Long, branchId: String, source: DocumentSource): DocumentSession? =
        branchDocumentSessions[branchId]
            ?: source.openDocumentSession(noteId, branchId)?.also { branchDocumentSessions[branchId] = it }

    fun removeBranch(branchId: String) {
        branchDocumentStates.remove(branchId)
        branchLoadCoordinators.remove(branchId)
        branchHistories.remove(branchId)
        branchDocumentSessions.remove(branchId)?.close()
        historyCoordinator.clearBranch(branchId)
    }

    /** [retainPageModels]: the note left the workspace and may reopen; memory eviction must not. */
    fun unloadHeavyweightState(retainPageModels: Boolean = false) {
        branchDocumentStates.values.forEach(CanvasDocumentState::clearHeavyweightState)
        branchDocumentStates.clear()
        branchLoadCoordinators.clear()
        branchHistories.keys.toList().forEach(historyCoordinator::clearBranch)
        branchHistories.clear()
        mathWorkspaceSessions.values.forEach(MathWorkspaceEditorSession::retirePreview)
        mathWorkspaceSessions.clear()
        branchDocumentSessions.values.forEach { session ->
            if (retainPageModels) session.closeRetainingPageModels() else session.close()
        }
        branchDocumentSessions.clear()
    }

    fun markActive(accessSequence: Long) {
        lastAccessSequence = accessSequence
        status = WorkspaceDocumentSessionStatus.Active
    }

    fun markIdle(accessSequence: Long) {
        if (status == WorkspaceDocumentSessionStatus.Active) lastAccessSequence = accessSequence
        if (status != WorkspaceDocumentSessionStatus.Unloaded && status != WorkspaceDocumentSessionStatus.Evicting) {
            status = WorkspaceDocumentSessionStatus.Idle
        }
    }

    fun registerRuntime(runtimeId: Any, hooks: WorkspaceDocumentRuntimeHooks) {
        runtimeHooks[runtimeId] = hooks
    }

    /** The last hooks remain until eviction so the journal barrier is still available after dispose. */
    fun detachRuntime(runtimeId: Any, hooks: WorkspaceDocumentRuntimeHooks) {
        runtimeHooks[runtimeId] = hooks
    }

    /** Waits for every attached canvas's queued writes; the hooks are captured now, before an unload. */
    fun journalBarrier(): suspend () -> Unit {
        val hooks = runtimeHooks.values.distinct()
        return { hooks.forEach { it.flushJournalBarrier() } }
    }

    fun pinReasons(): Set<WorkspaceDocumentPinReason> = buildSet {
        if (status == WorkspaceDocumentSessionStatus.Active) add(WorkspaceDocumentPinReason.ActivePane)
        runtimeHooks.values.forEach { hooks -> addAll(hooks.pinReasons()) }
        if (branchLoadCoordinators.values.any { it.state is DocumentLoadState.Loading }) {
            add(WorkspaceDocumentPinReason.LoadJob)
        }
    }

    suspend fun evictIfIdle(): Boolean = evictionMutex.withLock {
        if (status != WorkspaceDocumentSessionStatus.Idle) return@withLock false
        val nonFlushablePins = pinReasons() - WorkspaceDocumentPinReason.DirtyJournal
        if (nonFlushablePins.isNotEmpty()) return@withLock false
        status = WorkspaceDocumentSessionStatus.Evicting
        val hooks = runtimeHooks.values.distinct()
        try {
            hooks.forEach { it.flushJournalBarrier() }
            if ((pinReasons() - WorkspaceDocumentPinReason.DirtyJournal).isNotEmpty() ||
                WorkspaceDocumentPinReason.DirtyJournal in pinReasons()) {
                status = WorkspaceDocumentSessionStatus.Idle
                return@withLock false
            }
            hooks.forEach { it.cancelLoadsAndPrefetch() }
            branchLoadCoordinators.values.forEach(CanvasDocumentLoadCoordinator::reset)
            hooks.forEach { it.closeRuntimeResources() }
            unloadHeavyweightState()
            runtimeHooks.clear()
            status = WorkspaceDocumentSessionStatus.Unloaded
            true
        } catch (failure: Throwable) {
            status = WorkspaceDocumentSessionStatus.Idle
            throw failure
        }
    }

    fun estimatedHeavyweightBytes(): Long {
        val documentBytes = branchDocumentStates.values.sumOf { state ->
            val strokes = state.snapshotCurrentStrokes()
            strokes.sumOf { 160L + it.points.size.toLong() * 32L } +
                state.mathWidgets.size * 1_024L + state.imageObjects.size * 512L
        }
        return documentBytes + branchDocumentSessions.values.sumOf(DocumentSession::estimatedMaterializedBytes)
    }
}

/** Pane/document view state retained independently from the shared document. */
internal class WorkspaceRetainedPaneState {
    val canvasUiState = CanvasUiState(initialSavedCanvasPageHeight = null)
    var readingEntryViewport: PreciseViewportPosition? = null
    private val mathViewports = mutableMapOf<Triple<Long, Long, Long>, MathPaneViewportState>()
    private val mathDrafts = mutableMapOf<Triple<Long, Long, Long>, MathPaneDraftState>()

    fun canvasViewportPositionForPersistence(): PreciseViewportPosition =
        readingEntryViewport ?: canvasUiState.preciseViewportPosition()

    fun mathViewport(noteId: Long, workspaceId: Long, pageId: Long): MathPaneViewportState =
        mathViewports.getOrPut(Triple(noteId, workspaceId, pageId)) { MathPaneViewportState() }

    fun mathDraft(noteId: Long, workspaceId: Long, pageId: Long): MathPaneDraftState =
        mathDrafts.getOrPut(Triple(noteId, workspaceId, pageId)) { MathPaneDraftState() }
}

/** Transient math-page input retained per tab and workspace page, never persisted as note content. */
internal class MathPaneDraftState {
    var editorRequest: MathEditorRequest? by mutableStateOf(null)
    var editorDraft: MathEditorDraft? by mutableStateOf(null)
    var editorDraftKey: String? by mutableStateOf(null)
    val editorDrafts = mutableStateMapOf<String, MathEditorDraft>()
    var editorVisible by mutableStateOf(false)
    var selectedWidgetIndex: Int? by mutableStateOf(null)

    var pointSettingsWidgetId: Long? by mutableStateOf(null)
    var pointSettingsWidgetIndex: Int? by mutableStateOf(null)
    var pointSettingsVisible by mutableStateOf(false)
    var pointSettingsDraft: MathPointSettingsDraft? by mutableStateOf(null)
    var pointSettingsPreviewWidget: MathWidget? by mutableStateOf(null)
    val pointSettingsDrafts = mutableStateMapOf<Long, MathPointSettingsDraft>()
    val pointSettingsPreviews = mutableStateMapOf<Long, MathWidget>()

    var lineSettingsWidgetId: Long? by mutableStateOf(null)
    var lineSettingsWidgetIndex: Int? by mutableStateOf(null)
    var lineSettingsVisible by mutableStateOf(false)
    var lineSettingsDraft: MathLineSettingsDraft? by mutableStateOf(null)
    var lineSettingsPreviewWidget: MathWidget? by mutableStateOf(null)
    val lineSettingsDrafts = mutableStateMapOf<Long, MathLineSettingsDraft>()
    val lineSettingsPreviews = mutableStateMapOf<Long, MathWidget>()

    var circleSettingsWidgetId: Long? by mutableStateOf(null)
    var circleSettingsWidgetIndex: Int? by mutableStateOf(null)
    var circleSettingsVisible by mutableStateOf(false)
    var circleSettingsDraft: MathCircleSettingsDraft? by mutableStateOf(null)
    var circleSettingsPreviewWidget: MathWidget? by mutableStateOf(null)
    val circleSettingsDrafts = mutableStateMapOf<Long, MathCircleSettingsDraft>()
    val circleSettingsPreviews = mutableStateMapOf<Long, MathWidget>()

    var functionSettingsWidgetId: Long? by mutableStateOf(null)
    var functionSettingsWidgetIndex: Int? by mutableStateOf(null)
    var functionSettingsVisible by mutableStateOf(false)
    var functionSettingsDraft: MathFunctionSettingsDraft? by mutableStateOf(null)
    var functionSettingsPreviewWidget: MathWidget? by mutableStateOf(null)
    val functionSettingsDrafts = mutableStateMapOf<Long, MathFunctionSettingsDraft>()
    val functionSettingsPreviews = mutableStateMapOf<Long, MathWidget>()

    var stylusPointPreviewPinned by mutableStateOf(false)
    var circleRadiusPreviewPinned by mutableStateOf(false)
    var circleThirdPointPreviewPinned by mutableStateOf(false)
    var angleLinePreviewPinned by mutableStateOf(false)

    var embedSelectionModeEnabled by mutableStateOf(false)
    var embedSelectionStartMathPoint by mutableStateOf<Offset?>(null)
    var embedSelectionCurrentMathPoint by mutableStateOf<Offset?>(null)

    var returnInFlight by mutableStateOf(false)
    var saveErrorMessage by mutableStateOf<String?>(null)

    fun hideFloatingUi() {
        editorVisible = false
        pointSettingsVisible = false
        lineSettingsVisible = false
        circleSettingsVisible = false
        functionSettingsVisible = false
        embedSelectionModeEnabled = false
    }
}
