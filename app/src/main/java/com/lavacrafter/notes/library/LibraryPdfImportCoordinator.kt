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
import com.lavacrafter.notes.data.PdfImportPreview
import com.lavacrafter.notes.data.PdfImportResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** Narrow persistence boundary used by the library PDF-import flow. */
interface LibraryPdfImportStore {
    suspend fun createNote(title: String, folderId: Long?): Long
    suspend fun discardCreatedNote(noteId: Long)
    suspend fun publishPreview(noteId: Long, result: NotePreviewGenerationResult)

    /** Puts an imported note first among the recent ones, as if it had been opened. */
    suspend fun recordOpened(noteId: Long)
}

/** Keeps PDF/branch implementation details out of the library UI. */
interface LibraryPdfImportGateway {
    suspend fun activeBranchId(noteId: Long): String?
    suspend fun importPdf(noteId: Long, branchId: String, sourceUri: Uri): LibraryPdfImportResult?

    /** [importPdf] for the [sourcePageIndexes] of [preview], which it uses up. */
    suspend fun importPdfPages(
        noteId: Long,
        branchId: String,
        preview: PdfImportPreview,
        sourcePageIndexes: List<Int>,
    ): LibraryPdfImportResult? = preview.use { null }
}

class DocumentLibraryPdfImportGateway(
    private val branchGateway: NoteBranchGateway,
    private val assetImportService: AssetImportService,
    private val pageOperations: NotePageOperations,
    private val previewOperations: NotePreviewOperations,
) : LibraryPdfImportGateway {
    override suspend fun activeBranchId(noteId: Long): String? =
        branchGateway.loadNoteBranches(noteId).firstOrNull { it.isActive }?.branchId

    override suspend fun importPdf(noteId: Long, branchId: String, sourceUri: Uri): LibraryPdfImportResult? =
        replacePlaceholder(noteId, branchId) { placeholderId ->
            assetImportService.importPdfReplacingPage(noteId, branchId, sourceUri, placeholderId)
        }

    override suspend fun importPdfPages(
        noteId: Long,
        branchId: String,
        preview: PdfImportPreview,
        sourcePageIndexes: List<Int>,
    ): LibraryPdfImportResult? = preview.use {
        replacePlaceholder(noteId, branchId) { placeholderId ->
            assetImportService.importPdfPagesReplacingPage(noteId, branchId, preview, placeholderId, sourcePageIndexes)
        }
    }

    private suspend fun replacePlaceholder(
        noteId: Long,
        branchId: String,
        import: suspend (placeholderPageId: Long) -> PdfImportResult?,
    ): LibraryPdfImportResult? {
        // Library creates a note before importing, so initialization has supplied one blank page 0.
        // This flow, unlike a regular import into an existing note, gives the PDF's first imported
        // page ownership of note page 0: the PDF's pages replace that page in one commit, so no
        // state with both the PDF and the blank page is ever written.
        val placeholder = pageOperations.loadPageContents(noteId, branchId).singleOrNull()
            ?.takeIf { it.pageIndex == 0 && it.pageKind == NotePageKind.STANDARD }
            ?: return null
        if (import(placeholder.pageId) == null) return null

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
    private val _importingNoteIds = MutableStateFlow(emptySet<Long>())

    /** Notes created but not filled yet, whoever imports them. Lists leave them out: a failed import removes them. */
    val importingNoteIds: StateFlow<Set<Long>> = _importingNoteIds.asStateFlow()

    suspend fun importPdfs(
        targetFolderId: Long?,
        uris: List<Uri>,
    ): LibraryPdfImportSummary =
        withContext(ioDispatcher) {
            val summary = SummaryBuilder()
            uris.forEach { uri ->
                importOne(
                    targetFolderId = targetFolderId,
                    uri = uri,
                    title = { defaultPdfNoteTitle(displayNameForUri(uri)) },
                    summary = summary,
                ) { noteId, branchId -> gateway.importPdf(noteId, branchId, uri) }
            }
            summary.build()
        }

    /**
     * Creates one note holding the [sourcePageIndexes] of [preview], which this uses up, as
     * [importPdfs] does for a whole PDF: the note is discarded again when the import fails.
     */
    suspend fun importPreviewedPdf(
        targetFolderId: Long?,
        preview: PdfImportPreview,
        sourcePageIndexes: List<Int>,
    ): LibraryPdfImportSummary =
        withContext(ioDispatcher) {
            preview.use {
                val summary = SummaryBuilder()
                importOne(
                    targetFolderId = targetFolderId,
                    uri = preview.sourceUri,
                    title = { defaultPdfNoteTitle(preview.displayName) },
                    summary = summary,
                ) { noteId, branchId -> gateway.importPdfPages(noteId, branchId, preview, sourcePageIndexes) }
                summary.build()
            }
        }

    private class SummaryBuilder {
        val importedNoteIds = mutableListOf<Long>()
        val failures = mutableListOf<LibraryPdfImportFailure>()
        fun build() = LibraryPdfImportSummary(importedNoteIds.toList(), failures.toList())
    }

    /** Adds the created note or the failure to [summary]. Rethrows cancellation after discarding the note. */
    private suspend fun importOne(
        targetFolderId: Long?,
        uri: Uri,
        title: () -> String,
        summary: SummaryBuilder,
        import: suspend (noteId: Long, branchId: String) -> LibraryPdfImportResult?,
    ) {
        var noteId: Long? = null
        try {
            noteId = store.createNote(title(), targetFolderId)
            val createdId = noteId
            _importingNoteIds.update { it + createdId }
            val branchId = requireNotNull(gateway.activeBranchId(noteId)) {
                "New note $noteId has no active branch."
            }
            val importResult = requireNotNull(import(noteId, branchId)) {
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
            try {
                store.recordOpened(noteId)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Throwable) {
                Log.e("LavaNote", "Failed to record the import of noteId=$noteId as opened", failure)
            }
            summary.importedNoteIds += noteId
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
            summary.failures += LibraryPdfImportFailure(uri, failure)
        } finally {
            val finishedNoteId = noteId
            if (finishedNoteId != null) _importingNoteIds.update { it - finishedNoteId }
        }
    }
}

internal fun defaultPdfNoteTitle(displayName: String?): String {
    val trimmed = displayName?.trim().orEmpty()
    val withoutExtension = trimmed.removeSuffix(".pdf").removeSuffix(".PDF").trim()
    return withoutExtension.ifBlank { "Imported PDF" }
}
