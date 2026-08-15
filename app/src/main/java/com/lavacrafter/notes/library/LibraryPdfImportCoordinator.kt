package com.lavacrafter.notes.library

import android.net.Uri
import com.lavacrafter.notes.data.AssetImportService
import com.lavacrafter.notes.data.NoteBranchGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Narrow persistence boundary used by the library PDF-import flow. */
interface LibraryPdfImportStore {
    suspend fun createNote(title: String, folderId: Long?): Long
    suspend fun discardCreatedNote(noteId: Long)
}

/** Keeps PDF/branch implementation details out of the library UI. */
interface LibraryPdfImportGateway {
    suspend fun activeBranchId(noteId: Long): String?
    suspend fun importPdf(noteId: Long, branchId: String, sourceUri: Uri): Boolean
}

class DocumentLibraryPdfImportGateway(
    private val branchGateway: NoteBranchGateway,
    private val assetImportService: AssetImportService,
) : LibraryPdfImportGateway {
    override suspend fun activeBranchId(noteId: Long): String? =
        branchGateway.loadNoteBranches(noteId).firstOrNull { it.isActive }?.branchId

    override suspend fun importPdf(noteId: Long, branchId: String, sourceUri: Uri): Boolean =
        assetImportService.importPdf(noteId, branchId, sourceUri) != null
}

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
                    check(gateway.importPdf(noteId, branchId, uri)) {
                        "Unable to import PDF into note $noteId."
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
