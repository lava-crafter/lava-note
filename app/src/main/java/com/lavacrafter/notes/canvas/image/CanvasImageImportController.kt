package com.lavacrafter.notes.canvas.image

/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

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

                if (documentState.activeNoteBranchId == branchId) {
                    // Storage took this ID from the note counter; the image's page may later unload (#141 I4).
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
