// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.image

import android.net.Uri
import com.lavacrafter.notes.canvas.CanvasDocumentState
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.ImageImportAssetPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable

internal class CanvasImageImportController(
    private val noteId: Long,
    private val contentRepository: DocumentSource,
    private val documentState: CanvasDocumentState,
    private val historyController: CanvasHistoryController,
    private val historyCanvasViewProvider: () -> com.lavacrafter.notes.HistoryCanvasView?,
    private val historyRedrawScheduler: HistoryRedrawScheduler,
    private val currentBranchIdProvider: () -> String,
    private val flushPersistence: suspend () -> Unit,
    /** Redraws the note's preview if the import made it stale. */
    private val refreshStalePreview: (branchId: String) -> Unit = {},
    private val scope: CoroutineScope,
) {
    fun importImage(
        sourceUri: Uri,
        pageIndex: Int,
        pageWidthPx: Float,
        pageHeightPx: Float,
        pageId: Long? = null,
        centerXOnPage: Float? = null,
        centerYOnPage: Float? = null,
        assetPolicy: ImageImportAssetPolicy = ImageImportAssetPolicy.PRESERVE_SOURCE,
        placement: ImageObjectData? = null,
        sourceLease: Closeable? = null,
        onStarted: () -> Unit,
        onImported: (ImageObjectData) -> Unit,
        onError: (String) -> Unit,
        onFinished: () -> Unit,
    ): Job {
        return scope.launch {
            onStarted()
            try {
                flushPersistence()
                val branchId = currentBranchIdProvider()
                val result = withContext(Dispatchers.IO) {
                    contentRepository.importImage(
                        noteId = noteId,
                        branchId = branchId,
                        sourceUri = sourceUri,
                        pageIndex = pageIndex,
                        pageWidthPx = pageWidthPx,
                        pageHeightPx = pageHeightPx,
                        pageId = pageId,
                        centerXOnPage = centerXOnPage,
                        centerYOnPage = centerYOnPage,
                        assetPolicy = assetPolicy,
                        placement = placement,
                    )
                } ?: throw IllegalStateException("Unable to import image. Supported formats: JPG, PNG, WEBP, BMP.")

                refreshStalePreview(branchId)
                if (documentState.activeNoteBranchId == branchId) {
                    // Storage took this ID from the note counter; the image's page may later unload.
                    documentState.raiseImageObjectIdFloor(result.imageObject.id + 1L)
                    documentState.imageObjects.add(result.imageObject)
                    documentState.bumpLayoutRevision("image-import")
                    synchronized(documentState.drawingData.lock) {
                        historyController.addUndoAction(com.lavacrafter.notes.data.HistoryAction.AddImageObject(result.imageObject))
                        historyController.clearRedo()
                    }
                    historyRedrawScheduler.requestRedraw("selection-mutated")
                    onImported(result.imageObject)
                }
            } catch (throwable: Throwable) {
                if (throwable is java.util.concurrent.CancellationException) {
                    throw throwable
                }
                onError(throwable.message?.takeIf { it.isNotBlank() } ?: "Unable to import image.")
            } finally {
                onFinished()
            }
        }.also { job -> job.invokeOnCompletion { sourceLease?.close() } }
    }
}
