// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import android.net.Uri
import android.util.Log
import com.lavacrafter.notes.data.AssetImportService
import com.lavacrafter.notes.data.NoteBranchGateway
import com.lavacrafter.notes.data.NotePageKind
import com.lavacrafter.notes.data.NotePageOperations
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.data.NotePreviewOperations
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Narrow persistence boundary used by the library PDF-import flow. */
interface LibraryPdfImportStore {
    suspend fun createNote(title: String, folderId: Long?): Long
    suspend fun discardCreatedNote(noteId: Long)
    suspend fun publishPreview(noteId: Long, result: NotePreviewGenerationResult)
}

/** Keeps PDF/branch implementation details out of the library UI. */
interface LibraryPdfImportGateway {
    suspend fun activeBranchId(noteId: Long): String?
    suspend fun importPdf(noteId: Long, branchId: String, sourceUri: Uri): LibraryPdfImportResult?
}

class DocumentLibraryPdfImportGateway(
    private val branchGateway: NoteBranchGateway,
    private val assetImportService: AssetImportService,
    private val pageOperations: NotePageOperations,
    private val previewOperations: NotePreviewOperations,
) : LibraryPdfImportGateway {
    override suspend fun activeBranchId(noteId: Long): String? =
        branchGateway.loadNoteBranches(noteId).firstOrNull { it.isActive }?.branchId

    override suspend fun importPdf(noteId: Long, branchId: String, sourceUri: Uri): LibraryPdfImportResult? {
        // Library creates a note before importing, so initialization has supplied one blank page 0.
        // This flow, unlike a regular import into an existing note, gives source page 0 ownership of
        // note page 0: the PDF's pages replace that page in one commit (#141 PR7, F2), so no state
        // with both the PDF and the blank page is ever written.
        val placeholder = pageOperations.loadPageContents(noteId, branchId).singleOrNull()
            ?.takeIf { it.pageIndex == 0 && it.pageKind == NotePageKind.STANDARD }
            ?: return null
        if (assetImportService.importPdfReplacingPage(noteId, branchId, sourceUri, placeholder.pageId) == null) return null

        val previewResult = try {
            previewOperations.refreshPreview(noteId, branchId)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Throwable) {
            NotePreviewGenerationResult.Failed(failure)
        }
        return LibraryPdfImportResult(previewResult)
    }
}

/** Separates successful PDF persistence from best-effort preview generation. */
data class LibraryPdfImportResult(val previewResult: NotePreviewGenerationResult)

data class LibraryPdfImportFailure(val uri: Uri, val cause: Throwable? = null)

data class LibraryPdfImportSummary(
    val importedNoteIds: List<Long>,
    val failures: List<LibraryPdfImportFailure>,
) {
    val importedCount: Int get() = importedNoteIds.size
    val failedCount: Int get() = failures.size
}

/**
 * Creates one note per PDF and makes every item independently recoverable.
 *
 * The coordinator owns the create/import/rollback transaction-like sequence; composables only
 * supply the current folder and picker URIs.
 */
class LibraryPdfImportCoordinator(
    private val store: LibraryPdfImportStore,
    private val gateway: LibraryPdfImportGateway,
    private val displayNameForUri: (Uri) -> String?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun importPdfs(
        targetFolderId: Long?,
        uris: List<Uri>,
        onNoteCreated: suspend (Long) -> Unit = {},
        onNoteFinished: suspend (Long) -> Unit = {},
    ): LibraryPdfImportSummary =
        withContext(ioDispatcher) {
            com.lavacrafter.notes.performance.StartupStateObservation.observer?.event("pdf-import")
            val importedNoteIds = mutableListOf<Long>()
            val failures = mutableListOf<LibraryPdfImportFailure>()
            uris.forEach { uri ->
                var noteId: Long? = null
                try {
                    val title = defaultPdfNoteTitle(displayNameForUri(uri))
                    noteId = store.createNote(title, targetFolderId)
                    onNoteCreated(noteId)
                    val branchId = requireNotNull(gateway.activeBranchId(noteId)) {
                        "New note $noteId has no active branch."
                    }
                    val importResult = requireNotNull(gateway.importPdf(noteId, branchId, uri)) {
                        "Unable to import PDF into note $noteId."
                    }
                    when (val previewResult = importResult.previewResult) {
                        is NotePreviewGenerationResult.Generated,
                        NotePreviewGenerationResult.Empty -> {
                            try {
                                store.publishPreview(noteId, previewResult)
                            } catch (cancellation: CancellationException) {
                                throw cancellation
                            } catch (failure: Throwable) {
                                Log.e("LavaNote", "Failed to publish PDF preview for noteId=$noteId", failure)
                            }
                        }
                        is NotePreviewGenerationResult.Failed -> Unit
                    }
                    importedNoteIds += noteId
                } catch (cancellation: CancellationException) {
                    val createdNoteId = noteId
                    if (createdNoteId != null) {
                        try {
                            store.discardCreatedNote(createdNoteId)
                        } catch (cleanupFailure: Throwable) {
                            cancellation.addSuppressed(cleanupFailure)
                        }
                    }
                    throw cancellation
                } catch (failure: Throwable) {
                    val createdNoteId = noteId
                    if (createdNoteId != null) {
                        try {
                            store.discardCreatedNote(createdNoteId)
                        } catch (cleanupFailure: Throwable) {
                            failure.addSuppressed(cleanupFailure)
                        }
                    }
                    failures += LibraryPdfImportFailure(uri, failure)
                } finally {
                    val finishedNoteId = noteId
                    if (finishedNoteId != null) onNoteFinished(finishedNoteId)
                }
            }
            LibraryPdfImportSummary(importedNoteIds, failures)
        }
}

internal fun defaultPdfNoteTitle(displayName: String?): String {
    val trimmed = displayName?.trim().orEmpty()
    val withoutExtension = trimmed.removeSuffix(".pdf").removeSuffix(".PDF").trim()
    return withoutExtension.ifBlank { "Imported PDF" }
}
