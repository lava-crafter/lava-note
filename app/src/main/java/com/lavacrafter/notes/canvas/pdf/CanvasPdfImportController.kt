package com.lavacrafter.notes.canvas.pdf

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
import com.lavacrafter.notes.PdfImportInsertionPoint
import com.lavacrafter.notes.data.DocumentSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

internal class CanvasPdfImportController(
    private val noteId: Long,
    private val contentRepository: DocumentSource,
    private val currentBranchId: () -> String,
    private val flushPersistence: suspend () -> Unit,
    private val refreshPreview: suspend (String) -> Unit,
    private val scope: CoroutineScope,
) {
    private val importInFlight = AtomicBoolean(false)

    fun importPdf(
        sourceUri: Uri,
        insertionPoint: PdfImportInsertionPoint,
        currentPageIndex: Int,
        pageCount: Int,
        resolveInsertAtPageIndex: (PdfImportInsertionPoint, Int, Int) -> Int,
        onStarted: () -> Unit,
        onImported: (successMessage: String) -> Unit,
        onError: (errorMessage: String) -> Unit,
        onFinished: () -> Unit,
    ): Job {
        val insertionPageIndex = resolveInsertAtPageIndex(
            insertionPoint,
            currentPageIndex,
            pageCount,
        )
        if (!importInFlight.compareAndSet(false, true)) {
            return scope.launch {
                onError("PDF import is already in progress.")
            }
        }
        return scope.launch {
            onStarted()
            try {
                flushPersistence()
                val result = withContext(Dispatchers.IO) {
                    contentRepository.importPdf(
                        noteId = noteId,
                        branchId = currentBranchId(),
                        sourceUri = sourceUri,
                        insertAtPageIndex = insertionPageIndex,
                    )
                }
                if (result != null && result.insertedPageCount > 0 && result.insertedPageStart == 0) {
                    refreshPreviewSafely("pdf import at page 0 noteId=$noteId")
                }
                val successMessage = if (result?.insertedPageCount ?: 0 > 0) {
                    "Imported ${result?.insertedPageCount ?: 0} PDF page(s) starting at page ${result?.insertedPageStart ?: 0 + 1}."
                } else {
                    "PDF import completed."
                }
                onImported(successMessage)
            } catch (throwable: Throwable) {
                if (throwable is java.util.concurrent.CancellationException) {
                    throw throwable
                }
                onError(throwable.message?.takeIf { it.isNotBlank() } ?: "Unable to import PDF.")
            } finally {
                importInFlight.set(false)
                onFinished()
            }
        }
    }

    private suspend fun refreshPreviewSafely(reason: String) {
        try {
            refreshPreview(reason)
        } catch (throwable: Throwable) {
            if (throwable is java.util.concurrent.CancellationException) {
                throw throwable
            }
            android.util.Log.e("CanvasScreen", "$reason preview refresh failed", throwable)
        }
    }
}
