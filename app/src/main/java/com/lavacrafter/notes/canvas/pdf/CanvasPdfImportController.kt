// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.pdf

import com.lavacrafter.notes.PdfImportInsertionPoint
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.PdfImportPreview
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

    /** Imports the [sourcePageIndexes] of [preview], which this takes over and closes whatever happens. */
    fun importPdf(
        preview: PdfImportPreview,
        sourcePageIndexes: List<Int>,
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
            preview.close()
            return scope.launch {
                onError("PDF import is already in progress.")
            }
        }
        return scope.launch {
            onStarted()
            try {
                flushPersistence()
                val result = withContext(Dispatchers.IO) {
                    contentRepository.importPdfPages(
                        noteId = noteId,
                        branchId = currentBranchId(),
                        preview = preview,
                        insertAtPageIndex = insertionPageIndex,
                        sourcePageIndexes = sourcePageIndexes,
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
        }.also { job -> job.invokeOnCompletion { preview.close() } }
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
