// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import android.net.Uri
import com.lavacrafter.notes.library.ExternalPdfOpenResult
import com.lavacrafter.notes.workspace.OpenNoteResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExternalPdfOpenOrchestrationTest {
    private val request = ExternalPdfOpenRequest(Uri.parse("content://documents/external.pdf"))

    @Test
    fun successfulImportOpensNoteThenNavigatesToWorkspace() = runBlocking {
        val calls = mutableListOf<String>()

        val outcome = handleExternalPdfOpenRequest(
            request = request,
            importToLostAndFound = {
                calls += "import:$it"
                ExternalPdfOpenResult.Success(noteId = 42L)
            },
            openStandaloneNote = {
                calls += "open:$it"
                OpenNoteResult.Opened
            },
            navigateToWorkspace = { calls += "navigate:$it" },
        )

        assertEquals(ExternalPdfOpenOutcome.Opened(42L), outcome)
        assertEquals(
            listOf("import:${request.uri}", "open:42", "navigate:42"),
            calls,
        )
    }

    @Test
    fun importFailureDoesNotOpenOrNavigate() = runBlocking {
        var opened = false
        var navigated = false
        val failure = IllegalStateException("broken PDF")

        val outcome = handleExternalPdfOpenRequest(
            request = request,
            importToLostAndFound = { ExternalPdfOpenResult.Failure(failure) },
            openStandaloneNote = {
                opened = true
                OpenNoteResult.Opened
            },
            navigateToWorkspace = { navigated = true },
        )

        assertEquals(ExternalPdfOpenOutcome.ImportFailed(failure), outcome)
        assertTrue(!opened)
        assertTrue(!navigated)
    }

    @Test
    fun maxDocumentsRetainsImportedNoteWithoutNavigation() = runBlocking {
        var navigated = false

        val outcome = handleExternalPdfOpenRequest(
            request = request,
            importToLostAndFound = { ExternalPdfOpenResult.Success(noteId = 73L) },
            openStandaloneNote = { OpenNoteResult.MaxDocuments },
            navigateToWorkspace = { navigated = true },
        )

        assertEquals(ExternalPdfOpenOutcome.RetainedInLostAndFound(73L), outcome)
        assertTrue(!navigated)
    }
}
