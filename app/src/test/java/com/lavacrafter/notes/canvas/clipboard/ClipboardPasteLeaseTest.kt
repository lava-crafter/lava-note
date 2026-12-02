// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.clipboard

import android.net.Uri
import com.lavacrafter.notes.canvas.CanvasDocumentState
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.CoalescingHistoryRedrawScheduler
import com.lavacrafter.notes.canvas.image.CanvasImageImportController
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.manager.StrokeManager
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClipboardPasteLeaseTest {
    @Test fun pasteWaitingForPersistenceKeepsRetiredOriginalUntilImportFailure() = runBlocking {
        val fixture = Fixture()
        try {
            val job = fixture.paste()
            assertTrue(fixture.started)
            fixture.original.close()
            assertTrue("pending paste owns the file", fixture.original.file.isFile)
            fixture.flush.complete(Unit)
            job.join()
            assertTrue(fixture.failed)
            assertFalse(fixture.original.file.exists())
        } finally { fixture.close() }
    }

    @Test fun cancellingPasteDuringPersistenceReleasesRetiredOriginal() = runBlocking {
        val fixture = Fixture()
        try {
            val job = fixture.paste()
            fixture.original.close()
            assertTrue(fixture.original.file.isFile)
            job.cancelAndJoin()
            assertFalse(fixture.original.file.exists())
        } finally { fixture.close() }
    }

    @Test fun cancelledScopeReleasesLeaseEvenWhenPasteBodyNeverStarts() = runBlocking {
        val fixture = Fixture()
        try {
            fixture.scopeJob.cancel()
            fixture.original.close()
            fixture.paste().join()
            assertFalse(fixture.started)
            assertFalse(fixture.original.file.exists())
        } finally { fixture.close() }
    }

    private class Fixture : AutoCloseable {
        private val context = RuntimeEnvironment.getApplication()
        private val source = File(context.cacheDir, "pending-paste.png").apply { writeBytes(byteArrayOf(1)) }
        val original = ClipboardOriginal.copy(context, source)
        private val lease = requireNotNull(original.acquire())
        val flush = CompletableDeferred<Unit>()
        val scopeJob = Job()
        var started = false
        var failed = false
        private val document = CanvasDocumentState()
        private val controller = CanvasImageImportController(
            noteId = 1L,
            contentRepository = NoteContentRepository(context, StrokeManager()),
            documentState = document,
            historyController = CanvasHistoryController(document.drawingData, document.imageObjects),
            historyCanvasViewProvider = { null },
            historyRedrawScheduler = CoalescingHistoryRedrawScheduler(onScheduledRedraw = { _: String -> }),
            currentBranchIdProvider = { "main" },
            flushPersistence = { flush.await(); error("persistence failed") },
            scope = CoroutineScope(scopeJob + Dispatchers.Unconfined),
        )

        fun paste() = controller.importImage(Uri.fromFile(original.file), 0, 100f, 100f,
            sourceLease = lease, onStarted = { started = true }, onImported = { error("unexpected import") },
            onError = { failed = true }, onFinished = {})

        override fun close() { scopeJob.cancel(); lease.close(); original.close(); source.delete() }
    }
}
