// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import android.net.Uri
import kotlinx.coroutines.CancellationException

const val LOST_AND_FOUND_FOLDER_NAME = "Lost+found"

sealed interface ExternalPdfOpenResult {
    data class Success(val noteId: Long) : ExternalPdfOpenResult
    data class Failure(val cause: Throwable?) : ExternalPdfOpenResult
}

sealed interface ExternalPdfPlacementResult {
    data object Moved : ExternalPdfPlacementResult
    data object NoteNotFound : ExternalPdfPlacementResult
    data class Failure(val cause: Throwable) : ExternalPdfPlacementResult
}

/** Places externally opened PDFs in Lost+found while reusing the library import transaction. */
class ExternalPdfOpenCoordinator(
    private val libraryRepository: LibraryRepository,
    private val pdfImportCoordinator: LibraryPdfImportCoordinator,
) {
    suspend fun importToLostAndFound(uri: Uri): ExternalPdfOpenResult {
        return try {
            val lostAndFoundId = libraryRepository.ensureRootFolder(LOST_AND_FOUND_FOLDER_NAME)
            val summary = pdfImportCoordinator.importPdfs(
                targetFolderId = lostAndFoundId,
                uris = listOf(uri),
            )
            summary.importedNoteIds.singleOrNull()?.let(ExternalPdfOpenResult::Success)
                ?: ExternalPdfOpenResult.Failure(
                    summary.failures.singleOrNull()?.cause
                        ?: IllegalStateException("External PDF import produced no result."),
                )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Throwable) {
            ExternalPdfOpenResult.Failure(failure)
        }
    }

    suspend fun moveToFolder(noteId: Long, folderId: Long?): ExternalPdfPlacementResult {
        return try {
            if (libraryRepository.moveNote(noteId, folderId)) {
                ExternalPdfPlacementResult.Moved
            } else {
                ExternalPdfPlacementResult.NoteNotFound
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Throwable) {
            ExternalPdfPlacementResult.Failure(failure)
        }
    }
}
