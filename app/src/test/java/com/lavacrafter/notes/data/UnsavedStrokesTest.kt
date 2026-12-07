// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import com.lavacrafter.notes.data.storagelab.StorageLab
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UnsavedStrokesTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val written = java.util.Collections.synchronizedList(mutableListOf<Int>())
    @Volatile private var failingBranches = emptySet<String>()
    @Volatile private var branchExists = true
    @Volatile private var attempts = 0

    @After
    fun tearDown() = scope.cancel()

    private fun unsaved(retryMillis: Long) = UnsavedStrokes(
        scope, branchExists = { _, _ -> branchExists }, firstRetryMillis = retryMillis, lastRetryMillis = retryMillis,
    ) { _, mutations ->
        attempts++
        if (mutations.single().branchId in failingBranches) throw IOException("no space")
        written += mutations.single().targetIds
    }

    private fun remove(id: Int, branch: String = "main") = listOf(BranchNoteMutation(branch, OpType.REMOVE_MANY, targetIds = listOf(id)))

    private suspend fun assertNotSaved(block: suspend () -> Unit) {
        try {
            block()
        } catch (_: UnsavedStrokesException) {
            return
        }
        fail("expected UnsavedStrokesException")
    }

    private suspend fun awaitSaved(unsaved: UnsavedStrokes) = withTimeout(10_000) {
        unsaved.failingNotes.first { it.isEmpty() }
    }

    @Test
    fun failedBatchesAreWrittenInOrderByTheTimer() = runBlocking {
        val unsaved = unsaved(retryMillis = 20)
        failingBranches = setOf("main")
        assertNotSaved { unsaved.save(1, remove(1)) }
        assertNotSaved { unsaved.save(1, remove(2)) }
        assertEquals(setOf(1L), unsaved.failingNotes.value)
        assertTrue(unsaved.hasUnsaved(1))

        failingBranches = emptySet()
        awaitSaved(unsaved)

        assertEquals(listOf(1, 2), written)
        assertFalse(unsaved.hasUnsaved(1))
        unsaved.save(1, remove(3))
        assertEquals(listOf(1, 2, 3), written)
    }

    @Test
    fun whileFailingNewBatchesOnlyQueue() = runBlocking {
        val unsaved = unsaved(retryMillis = 60_000)
        failingBranches = setOf("main")
        repeat(5) { assertNotSaved { unsaved.save(1, remove(it)) } }
        assertEquals(1, attempts)

        failingBranches = emptySet()
        unsaved.retry(1)
        assertEquals(listOf(0, 1, 2, 3, 4), written)
        assertTrue(unsaved.failingNotes.value.isEmpty())
    }

    @Test
    fun oneBranchDoesNotHoldUpAnother() = runBlocking {
        val unsaved = unsaved(retryMillis = 60_000)
        failingBranches = setOf("damaged")
        assertNotSaved { unsaved.save(1, remove(1, "damaged")) }
        unsaved.save(1, remove(2, "main"))
        assertEquals(listOf(2), written)
        assertNotSaved { unsaved.retry(1) }
        unsaved.retry(1, "main")
        assertEquals(remove(1, "damaged"), unsaved.startRead(1, "damaged").use { it.changes() })
        assertTrue(unsaved.startRead(1, "main").use { it.changes() }.isEmpty())
        assertEquals(setOf(1L), unsaved.failingNotes.value)
    }

    @Test
    fun strokesOfADeletedBranchAreNotWrittenBack() = runBlocking {
        val unsaved = unsaved(retryMillis = 60_000)
        failingBranches = setOf("main")
        assertNotSaved { unsaved.save(1, remove(1)) }
        failingBranches = emptySet()
        branchExists = false
        unsaved.retry(1)
        assertTrue(written.isEmpty())
        assertFalse(unsaved.hasUnsaved(1))
        assertTrue(unsaved.failingNotes.value.isEmpty())
    }

    @Test
    fun aCancelledCallerDoesNotStopTheWrite() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var done = false
        val unsaved = UnsavedStrokes(scope, { _, _ -> true }) { _, _ ->
            started.complete(Unit)
            release.await()
            done = true
        }
        val caller = launch(Dispatchers.IO) { unsaved.save(1, remove(1)) }
        started.await()
        caller.cancel()
        release.complete(Unit)
        caller.join()
        assertTrue(done)
        assertFalse(unsaved.hasUnsaved(1))
    }

    @Test
    fun savedLaterWithoutACaller() = runBlocking {
        val unsaved = unsaved(retryMillis = 60_000)
        unsaved.saveLater(1, remove(1))
        withTimeout(10_000) { while (unsaved.hasUnsaved(1)) kotlinx.coroutines.delay(5) }
        assertEquals(listOf(1), written)
    }

    @Test
    fun savedLaterAtOnceThoughAnEarlierFailureLeftALongDelay() = runBlocking {
        val unsaved = unsaved(retryMillis = 60_000)
        failingBranches = setOf("main")
        assertNotSaved { unsaved.save(1, remove(1)) }
        failingBranches = emptySet()
        unsaved.retry(1)

        unsaved.saveLater(1, remove(2))

        withTimeout(10_000) { while (unsaved.hasUnsaved(1)) kotlinx.coroutines.delay(5) }
        assertEquals(listOf(1, 2), written)
    }

    @Test
    fun aNewFailureAfterAManualRetryIsRetriedSoon() = runBlocking {
        val unsaved = UnsavedStrokes(scope, { _, _ -> true }, firstRetryMillis = 300, lastRetryMillis = 60_000) { _, _ ->
            attempts++
            if (failingBranches.isNotEmpty()) throw IOException("no space")
        }
        failingBranches = setOf("main")
        assertNotSaved { unsaved.save(1, remove(1)) }
        // Past a few retries the timer waits for seconds.
        withTimeout(20_000) { while (attempts < 5) kotlinx.coroutines.delay(5) }
        failingBranches = emptySet()
        unsaved.retry(1)
        failingBranches = setOf("main")
        assertNotSaved { unsaved.save(1, remove(2)) }
        failingBranches = emptySet()
        withTimeout(2_000) { unsaved.failingNotes.first { it.isEmpty() } }
        Unit
    }

    @Test
    fun aReadDoesNotBringBackAStrokeErasedMeanwhile() = runBlocking {
        val unsaved = unsaved(retryMillis = 60_000)
        val stroke = StorageLab.stroke(1, pageId = 7, pageIndex = 0)
        failingBranches = setOf("main")
        val add = listOf(BranchNoteMutation("main", OpType.ADD, stroke = stroke))
        assertNotSaved { unsaved.save(1, add) }
        unsaved.startRead(1, "main").use { read ->
            failingBranches = emptySet()
            unsaved.retry(1)
            unsaved.save(1, remove(1))
            assertFalse(unsaved.hasUnsaved(1))
            // The disk was read after both were saved, or between them.
            assertTrue(emptyList<com.lavacrafter.notes.manager.Stroke>().withUnsaved(read.changes()).isEmpty())
            assertTrue(listOf(stroke).withUnsaved(read.changes()).isEmpty())
        }
        assertTrue(unsaved.startRead(1, "main").use { it.changes() }.isEmpty())
    }

    @Test
    fun strokesOfADeletedPageAreNotPartOfTheBranch() {
        val strokes = listOf(7L, 8L).map { StorageLab.stroke(it.toInt(), pageId = it, pageIndex = 0) }
        val unsaved = strokes.map { BranchNoteMutation("main", OpType.ADD, stroke = it) }
        val shown = emptyList<com.lavacrafter.notes.manager.Stroke>().withUnsaved(unsaved, listOf(PageContentData(pageId = 8, pageIndex = 0)))
        assertEquals(listOf(8), shown.map { it.id })
    }

    @Test
    fun aPageShowsItsUnsavedStrokes() {
        val kept = StorageLab.stroke(1, pageId = 7, pageIndex = 0)
        val erased = StorageLab.stroke(2, pageId = 7, pageIndex = 0)
        val movedAway = StorageLab.stroke(3, pageId = 7, pageIndex = 0)
        val added = StorageLab.stroke(4, pageId = 7, pageIndex = 0)
        val page = DocumentPageSnapshot(pageIndex = 0, pageId = 7, strokes = listOf(kept, erased, movedAway))
        val unsaved = remove(2) + listOf(movedAway.copy(pageId = 8, pageIndex = 1), added)
            .map { BranchNoteMutation("main", OpType.ADD, stroke = it) }

        val shown = page.withUnsaved(unsaved)

        assertEquals(listOf(1, 4), shown.strokes.map { it.id })
        assertEquals(listOf(1, 4), shown.withUnsaved(unsaved).strokes.map { it.id })
        assertSame(page, page.withUnsaved(remove(99)))
    }

    @Test
    fun aDemandKeepsStrokesThatAreSavedWhileItReads() = runBlocking {
        val stroke = StorageLab.stroke(1, pageId = 7, pageIndex = 0)
        val unsaved = UnsavedStrokes(scope, { _, _ -> true }, firstRetryMillis = 60_000) { _, _ ->
            if (failingBranches.isNotEmpty()) throw IOException("no space")
        }
        failingBranches = setOf("main")
        assertNotSaved { unsaved.save(1, listOf(BranchNoteMutation("main", OpType.ADD, stroke = stroke))) }
        val session = PageBackedDocumentSession(
            noteId = 1,
            branchId = "main",
            manifestLoader = { NoteManifest(1, "main", 1, listOf(PageContentData(pageId = 7, pageIndex = 0)), emptyList(), 0) },
            pageLoader = { _, pageId ->
                // Read before the retry wrote the stroke; saved by the time the demand returns.
                DocumentPageSnapshot(pageIndex = 0, pageId = pageId).also {
                    failingBranches = emptySet()
                    unsaved.retry(1)
                }
            },
            readUnsavedStrokes = { unsaved.startRead(1, "main") },
        )
        val shown = session.updateDemand(DocumentPageDemand("pane", setOf(7L)))
        assertEquals(listOf(stroke), shown.readyPages.single().strokes)
        session.close()
    }
}
