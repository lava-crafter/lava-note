// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.clipboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.automation.DeviceTestFixture
import com.lavacrafter.notes.canvas.CanvasDocumentState
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.CoalescingHistoryRedrawScheduler
import com.lavacrafter.notes.canvas.image.CanvasImageImportController
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.manager.StrokeManager
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClipboardOriginalCleanupDeviceTest {
    @Test fun replacingCopyAndClearingInternalClipboardReleaseOriginals() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = source(context)
        CanvasClipboardWriter(context).use { writer ->
            val first = writer.writeImage(1L, image(source), null).getOrThrow()
            val second = writer.writeImage(1L, image(source), null).getOrThrow()
            assertFalse(File(first.sourcePath).exists())
            assertTrue(File(second.sourcePath).isFile)
            writer.retireOriginal(first.sourcePath)
            assertTrue("retiring an older original leaves the current one", File(second.sourcePath).isFile)
            writer.retireOriginal(second.sourcePath)
            assertFalse(File(second.sourcePath).exists())
        }
        source.delete()
    }

    @Test fun replacingSystemClipboardReleasesOriginalAndClosingWriterKeepsSystemSnapshot() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val source = source(context)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        try {
            CanvasClipboardWriter(context).use { writer ->
                val copy = writer.writeImage(1L, image(source), null).getOrThrow()
                instrumentation.runOnMainSync { clipboard.setPrimaryClip(ClipData.newPlainText("replacement", "text")) }
                val deadline = SystemClock.uptimeMillis() + 5_000
                while (File(copy.sourcePath).exists() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(20)
                assertFalse("external clipboard replacement must retire the original", File(copy.sourcePath).exists())
                val second = writer.writeImage(1L, image(source), null).getOrThrow()
                val uri = requireNotNull(clipboard.primaryClip).getItemAt(0).uri
                writer.close()
                assertFalse(File(second.sourcePath).exists())
                val bitmap = context.contentResolver.openInputStream(requireNotNull(uri)).use(BitmapFactory::decodeStream)
                assertNotNull(bitmap)
                assertEquals(Color.GREEN, bitmap.getPixel(0, 0))
                bitmap.recycle()
            }
        } finally { scenario.close(); source.delete() }
    }

    @Test fun closingAndReplacingClipboardDuringPendingPasteKeepsOriginalUntilImportCompletes() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = DeviceTestFixture(context)
        val noteId = fixture.seedNote("clipboard-cleanup", "PASTE-LEASE", "Clipboard paste lease")
        val source = source(context)
        val scopeJob = Job()
        val writer = CanvasClipboardWriter(context)
        val replacement = CanvasClipboardWriter(context)
        val flush = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val errors = mutableListOf<String>()
        try {
            val copy = writer.writeImage(noteId, image(source), null).getOrThrow()
            val originalFile = File(copy.sourcePath)
            val originalBytes = originalFile.readBytes()
            val document = CanvasDocumentState()
            val controller = CanvasImageImportController(noteId,
                NoteContentRepository(context, StrokeManager()), document,
                CanvasHistoryController(document.drawingData, document.imageObjects),
                historyCanvasViewProvider = { null },
                historyRedrawScheduler = CoalescingHistoryRedrawScheduler(onScheduledRedraw = { _: String -> }),
                currentBranchIdProvider = { "main" }, flushPersistence = { flush.await() },
                scope = CoroutineScope(scopeJob + Dispatchers.Main.immediate))
            val job = controller.importImage(Uri.fromFile(originalFile), 0, 500f, 500f,
                placement = copy, sourceLease = requireNotNull(writer.acquireOriginal(copy)),
                onStarted = { started.complete(Unit) }, onImported = {}, onError = errors::add, onFinished = {})
            withTimeout(15_000) { started.await() }
            writer.close()
            val nextCopy = replacement.writeImage(noteId, image(source), null).getOrThrow()
            assertTrue("queued paste must keep its source after owner closes and clipboard changes", originalFile.isFile)
            flush.complete(Unit)
            withTimeout(30_000) { job.join() }
            assertTrue(errors.toString(), errors.isEmpty())
            assertFalse("last paste completion must delete retired original", originalFile.exists())
            val pasted = fixture.imageObjects(noteId).single()
            assertArrayEquals(originalBytes, File(fixture.fileStore.noteDir(noteId), pasted.sourcePath).readBytes())
            assertTrue("other clipboard owner must survive", File(nextCopy.sourcePath).isFile)
        } finally {
            scopeJob.cancelAndJoin()
            writer.close()
            replacement.close()
            source.delete()
            fixture.fileStore.deleteNoteFiles(noteId)
        }
    }

    private fun source(context: Context): File {
        val source = File.createTempFile("clipboard-cleanup-", ".png", context.cacheDir)
        val bitmap = Bitmap.createBitmap(48, 32, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.GREEN)
        source.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
        return source
    }

    private fun image(source: File) = ImageObjectData(1L, 0, 1L, source.path, 0f, 0f, 48f, 32f, 48, 32)
}
