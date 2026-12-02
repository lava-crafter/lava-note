// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.*
import org.junit.Test
import com.lavacrafter.notes.performance.StartupStateObservation
import com.lavacrafter.notes.ink.pdf.SharedDocumentRegistry
import com.lavacrafter.notes.data.PageBackedDocumentSession

class ProfileLibraryBaselineStateTest {
    private fun ready(): ProfileLibraryBaselineState = ProfileLibraryBaselineState().apply {
        activityCreated()
        routeChanged("home")
        foldersLoaded("folders")
        ready("workspace-catalog")
        ready("workspace-recovery")
        notesLoaded("1", "notes")
        libraryState("1", true, 0, 0, "notes", "folders")
    }

    @Test fun freshStateIsNotReadyAndDoesNotObserveFrames() {
        val state = ProfileLibraryBaselineState()
        assertFalse(state.observeLibraryFrames)
        assertFalse(state.pristine(state.snapshot()))
    }

    @Test fun onlyPristineFirstActivityCanBeUsed() {
        val state = ready()
        assertTrue(state.pristine(state.snapshot()))
        state.claim()
        assertTrue(state.observeLibraryFrames)
    }

    @Test fun secondClaimCannotResetProcessHistory() {
        val state = ready()
        state.claim()
        assertThrows(IllegalStateException::class.java) { state.claim() }
    }

    @Test fun activityRecreationAndEarlierActivitiesAreNotFreshProcesses() {
        val state = ready()
        state.activityCreated()
        assertFalse(state.pristine(state.snapshot()))
        assertThrows(IllegalStateException::class.java) { state.claim() }
    }

    @Test fun everyProhibitedEventIsStickyAndMonotonic() {
        ProfileLibraryBaselineState.eventFields.forEach { (event, field) ->
            val state = ready()
            val before = state.snapshot()["generation"] as Long
            state.event(event)
            state.event(event)
            state.libraryState("1", true, 0, 0, "notes", "folders") // Returning resources/UI to zero is not a reset.
            assertEquals(field, 2L, state.snapshot()[field])
            assertEquals(before + 2, state.snapshot()["generation"])
            assertFalse(field, state.pristine(state.snapshot()))
        }
    }

    @Test fun leavingAndReturningHomeDoesNotEraseContamination() {
        val state = ready()
        state.routeChanged("settings")
        state.routeChanged("home")
        assertFalse(state.pristine(state.snapshot()))
        assertEquals(1L, state.snapshot()["interruptionEvents"])
    }

    @Test fun fixedReadinessNeedsFolderNotesLandingAndWorkspaceParts() {
        val state = ProfileLibraryBaselineState()
        state.activityCreated()
        state.routeChanged("home")
        state.libraryState("1", true, 0, 0, "notes", "folders")
        state.foldersLoaded("folders")
        state.notesLoaded("1", "notes")
        assertFalse(state.pristine(state.snapshot()))
        state.ready("workspace-catalog")
        assertFalse(state.pristine(state.snapshot()))
        state.ready("workspace-recovery")
        assertTrue(state.pristine(state.snapshot()))
    }

    @Test fun staleSelectionCannotCertifyANewLibraryView() {
        val state = ready()
        state.libraryState("2", true, 0, 0, "other-notes", "folders")
        assertFalse(state.pristine(state.snapshot()))
        state.notesLoaded("2", "other-notes")
        assertTrue(state.pristine(state.snapshot()))
    }

    @Test fun tabsImportsAndPendingLandingBlockReadiness() {
        val state = ready()
        state.libraryState("1", true, 1, 0, "notes", "folders")
        assertFalse(state.pristine(state.snapshot()))
        state.libraryState("1", true, 0, 1, "notes", "folders")
        assertFalse(state.pristine(state.snapshot()))
        state.libraryState("1", false, 0, 0, "notes", "folders")
        assertFalse(state.pristine(state.snapshot()))
    }

    @Test fun repeatedUnchangedUiDoesNotInvalidateSamples() {
        val state = ready()
        val before = state.snapshot()
        state.foldersLoaded("folders")
        state.notesLoaded("1", "notes")
        state.routeChanged("home")
        state.libraryState("1", true, 0, 0, "notes", "folders")
        assertEquals(before, state.snapshot())
    }

    @Test fun libraryRevisionChangeInvalidatesTheFixedReadySnapshot() {
        val state = ready()
        val before = state.snapshot()
        state.libraryState("1", true, 0, 0, "changed-notes", "folders")
        assertNotEquals(before, state.snapshot())
        assertFalse(state.pristine(state.snapshot()))
    }

    @Test fun queryReadyDoesNotCertifyOldUiPixels() {
        val state = ready()
        state.notesLoaded("1", "new-query")
        assertFalse(state.pristine(state.snapshot()))
        state.libraryState("1", true, 0, 0, "new-query", "folders")
        assertTrue(state.pristine(state.snapshot()))
        state.foldersLoaded("new-folders")
        assertFalse(state.pristine(state.snapshot()))
        state.libraryState("1", true, 0, 0, "new-query", "new-folders")
        assertTrue(state.pristine(state.snapshot()))
    }

    @Test fun drawCallbackIsOptInAndDoesNotInventCommit() {
        val state = ready()
        var draws = 0
        state.onLibraryDraw = { draws++ }
        state.libraryDrawn()
        assertEquals(0, draws)
        state.claim()
        state.libraryDrawn()
        assertEquals(1, draws)
        assertFalse(state.snapshot().containsKey("committedAtNanos"))
    }

    @Test fun actualPdfAcquireAndReleaseCannotEraseHistory() {
        val state = ready()
        val previous = StartupStateObservation.observer
        StartupStateObservation.observer = state
        try {
            val registry = SharedDocumentRegistry<String, Any> { }
            val first = registry.acquire("pdf") { Any() }!!
            val second = registry.acquire("pdf") { error("must share") }!!
            assertEquals(1, registry.openDocumentCount())
            assertEquals(2, registry.totalLeaseCount())
            first.release()
            first.release()
            second.release()
            assertEquals(0, registry.totalLeaseCount())
            assertEquals(0, registry.openDocumentCount())
            assertEquals(2L, state.snapshot()["pdfLeaseAcquireEvents"])
            assertFalse(state.pristine(state.snapshot()))
        } finally { StartupStateObservation.observer = previous }
    }

    @Test fun actualDocumentConstructionThenCloseIsNotANeverOpenedProcess() {
        val state = ready()
        val previous = StartupStateObservation.observer
        StartupStateObservation.observer = state
        try {
            val session = PageBackedDocumentSession(1, "branch", { error("no load") }, { _, _ -> error("no load") })
            session.close()
            assertEquals(1L, state.snapshot()["sessionOpenEvents"])
            assertFalse(state.pristine(state.snapshot()))
        } finally { StartupStateObservation.observer = previous }
    }

    @org.junit.Test
    fun redrawRequestsMoveTheTickTheLibraryDrawReads() {
        val state = ProfileLibraryBaselineState()
        val before = state.libraryRedrawTick.value
        state.requestLibraryRedraw()
        state.requestLibraryRedraw()
        org.junit.Assert.assertEquals(before + 2L, state.libraryRedrawTick.value)
    }
}
