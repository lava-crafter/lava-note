// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import android.util.Log
import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.StrokeSelectionState
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.data.NoteLoadResult
import com.lavacrafter.notes.data.DocumentPageDemand
import com.lavacrafter.notes.data.DocumentPagePinReason
import com.lavacrafter.notes.data.DocumentSession
import com.lavacrafter.notes.data.DocumentSessionClosedException
import com.lavacrafter.notes.data.DocumentViewportMotion
import com.lavacrafter.notes.data.DocumentMaterialization
import com.lavacrafter.notes.data.DocumentPageState
import com.lavacrafter.notes.data.PageStoreNeedsDegradedRecovery
import com.lavacrafter.notes.data.defaultNoteBranch

internal data class CanvasLoadResult(
    val savedCanvasWidth: Float?,
    val savedCanvasHeight: Float?,
    val savedCanvasPageHeight: Float?,
    val pendingOperationCount: Int,
    val previewMissing: Boolean,
    val previewStale: Boolean = false,
    val contentLoaded: Boolean,
    /**
     * The branch's page list and its previous version are both unreadable: nothing was loaded, and
     * only a rebuild with default page settings, which the user has to allow, can open it.
     */
    val pageListUnreadable: Boolean = false,
)

/** The page list and its previous version are unreadable; see [CanvasLoadResult.pageListUnreadable]. */
internal fun Throwable.needsPageListRecovery(): Boolean =
    generateSequence(this) { it.cause }.any { it is PageStoreNeedsDegradedRecovery }

/**
 * A page that came into view could not be read because the page list is unreadable. The session
 * keeps the manifest it read while nothing is written, so this shows up only as a failed page.
 */
internal fun DocumentMaterialization.needsPageListRecovery(): Boolean =
    states.values.any { (it as? DocumentPageState.Failed)?.cause?.needsPageListRecovery() == true }

internal class CanvasLoadController(
    private val noteId: Long,
    private val noteDao: NoteDao,
    private val contentRepository: DocumentSource,
    private val documentState: CanvasDocumentState,
    private val historyController: CanvasHistoryController,
    private val historyRedrawScheduler: HistoryRedrawScheduler,
    private val selectionController: SelectionController,
    private val strokeSelectionState: StrokeSelectionState,
    private val persistenceController: CanvasPersistenceController,
    private val currentBranchId: () -> String,
    private val historyCanvasViewProvider: () -> com.lavacrafter.notes.HistoryCanvasView?,
    private val documentSession: DocumentSession? = null,
    private val documentDemandOwnerId: String = "canvas-load-$noteId",
) {
    /**
     * Whether the last load was served by the page session. False until a load finishes, and after
     * one that fell back to the aggregate source because the session it was given had closed: the
     * session object is still there then, but nothing can be loaded through it.
     */
    @Volatile
    var pageSessionServedLastLoad: Boolean = false
        private set

    suspend fun loadNote(): CanvasLoadResult {
        val branchId = currentBranchId()
        val noteEntity = noteDao.getNoteById(noteId)
        val savedCanvasWidth = noteEntity?.canvasWidth
        val savedCanvasHeight = noteEntity?.canvasHeight
        val savedCanvasPageHeight = noteEntity?.canvasPageHeight

        var pageListUnreadable = false
        val (loadResult, materialization, contentLoaded) = try {
            try {
                val pageSession = documentSession
                if (pageSession == null) {
                    Triple(contentRepository.loadNote(noteId, currentBranchId()), null, true)
                } else {
                    val manifest = pageSession.manifest(refresh = true)
                    val firstPageId = manifest.pages.minByOrNull { it.pageIndex }?.pageId
                    val loaded = pageSession.updateDemand(
                        DocumentPageDemand(
                            ownerId = documentDemandOwnerId,
                            visiblePageIds = setOfNotNull(firstPageId),
                            motion = DocumentViewportMotion.PowerSaver,
                            pins = mapOf(DocumentPagePinReason.LoadJob to setOfNotNull(firstPageId)),
                            adjacentPageCount = 0,
                        ),
                    )
                    Triple(
                        NoteLoadResult(
                            strokes = emptyList(),
                            pageContents = manifest.pages,
                            noteBranches = manifest.noteBranches,
                            activeNoteBranchId = manifest.branchId,
                            pendingOperationCount = manifest.pendingOperationCount,
                        ),
                        loaded,
                        true,
                    )
                }
            } catch (closed: DocumentSessionClosedException) {
                // Retiring an in-flight load must not start an aggregate rebuild as a fallback.
                if (closed.cancelledInFlight) throw closed
                // Retained-document eviction can finish while a replacement Canvas is entering
                // composition. Do not publish an empty document from that stale session: the
                // aggregate source remains authoritative and keeps this load complete until the
                // next composition acquires a fresh page-backed session.
                Log.w("CanvasScreen", "page session closed during load noteId=$noteId; using aggregate source")
                Triple(contentRepository.loadNote(noteId, currentBranchId()), null, true)
            }
        } catch (t: Throwable) {
            if (t is java.util.concurrent.CancellationException) {
                throw t
            }
            Log.e("CanvasScreen", "loadNote failed noteId=$noteId", t)
            pageListUnreadable = t.needsPageListRecovery()
            Triple(
                NoteLoadResult(
                    strokes = emptyList(),
                    // The recovery, and a later load, must work on the branch that failed.
                    noteBranches = documentState.noteBranches.toList().ifEmpty { listOf(defaultNoteBranch()) },
                    activeNoteBranchId = branchId,
                    pendingOperationCount = 0,
                ),
                null,
                false,
            )
        }

        pageSessionServedLastLoad = materialization != null
        if (materialization != null) documentState.applyMaterialization(materialization)
        else documentState.applyLoadResult(loadResult)
        if (contentLoaded) {
            documentState.raiseImageObjectIdFloor(runCatching { contentRepository.imageObjectIdFloor(noteId) }
                .onFailure { if (it is java.util.concurrent.CancellationException) throw it }
                .getOrDefault(0L))
        }
        historyController.clearHistory()
        selectionController.clearSelection()
        strokeSelectionState.clearSelectedStrokes()
        historyCanvasViewProvider()?.hiddenStrokeIds = emptySet()
        historyRedrawScheduler.flushNow("load-note")
        persistenceController.setPendingOperationCount(loadResult.pendingOperationCount)

        return CanvasLoadResult(
            savedCanvasWidth = savedCanvasWidth,
            savedCanvasHeight = savedCanvasHeight,
            savedCanvasPageHeight = savedCanvasPageHeight,
            pendingOperationCount = loadResult.pendingOperationCount,
            previewMissing = noteEntity?.previewPath == null,
            previewStale = contentLoaded && contentRepository.isPreviewStale(noteId),
            contentLoaded = contentLoaded,
            pageListUnreadable = pageListUnreadable,
        )
    }
}
