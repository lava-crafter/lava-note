// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import com.lavacrafter.notes.library.ExternalPdfOpenResult
import com.lavacrafter.notes.workspace.OpenNoteResult

internal sealed interface ExternalPdfOpenOutcome {
    data class Opened(val noteId: Long) : ExternalPdfOpenOutcome
    data class RetainedInLostAndFound(val noteId: Long) : ExternalPdfOpenOutcome
    data class ImportFailed(val cause: Throwable?) : ExternalPdfOpenOutcome
}

/**
 * Coordinates one external request, after the user chose its pages, without owning Android intent,
 * import, or navigation state.
 */
internal suspend fun handleExternalPdfOpenRequest(
    importToLostAndFound: suspend () -> ExternalPdfOpenResult,
    openStandaloneNote: suspend (Long) -> OpenNoteResult,
    navigateToWorkspace: (Long) -> Unit,
): ExternalPdfOpenOutcome {
    return when (val importResult = importToLostAndFound()) {
        is ExternalPdfOpenResult.Failure -> ExternalPdfOpenOutcome.ImportFailed(importResult.cause)
        is ExternalPdfOpenResult.Success -> {
            when (openStandaloneNote(importResult.noteId)) {
                OpenNoteResult.MaxDocuments -> {
                    ExternalPdfOpenOutcome.RetainedInLostAndFound(importResult.noteId)
                }
                OpenNoteResult.Unavailable -> ExternalPdfOpenOutcome.ImportFailed(IllegalStateException("Imported note is no longer available"))
                OpenNoteResult.Activated,
                OpenNoteResult.Opened,
                -> {
                    navigateToWorkspace(importResult.noteId)
                    ExternalPdfOpenOutcome.Opened(importResult.noteId)
                }
            }
        }
    }
}
