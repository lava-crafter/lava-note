// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.clipboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.lavacrafter.notes.data.ImageObjectData
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [PausedImageProvider::class], instrumentedPackages = ["androidx.core.content"])
class StaleImageCopyTest {
    @Before fun resetGates() {
        PausedImageProvider.prepared = CountDownLatch(1)
        PausedImageProvider.resume = CountDownLatch(1)
    }

    @Test fun newerStrokeCopyIsKeptWhenOlderImageCompletionArrivesLate() = runBlocking<Unit> {
        val context = RuntimeEnvironment.getApplication()
        val source = File(context.cacheDir, "late-image.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val image = ImageObjectData(1L, 0, 1L, source.path, 0f, 0f, 10f, 10f)
        val request = CanvasClipboardCopyRequest()
        PausedImageProvider.resume.countDown()
        val copied = CanvasClipboardWriter(context).use { writer ->
            val copied = writer.writeImage(1L, image, null, request).getOrThrow()
            val state = com.lavacrafter.notes.StrokeSelectionState()
            CanvasClipboardCopyRequest()
            val strokes = listOf(com.lavacrafter.notes.data.StrokeData(1, emptyList(), 0, 1f, 0, pageIndex = 0))
            state.clipboardStrokeData = strokes
            request.complete {
                state.clipboardStrokeData = emptyList()
                state.clipboardImageObject = copied
            }
            assertEquals(strokes, state.clipboardStrokeData)
            org.junit.Assert.assertNull(state.clipboardImageObject)
            // #157: its snapshot is still the system clip, so the original stays until the clip moves on.
            assertTrue(File(copied.sourcePath).isFile)
            copied
        }
        assertFalse("closing the writer releases the original", File(copied.sourcePath).exists())
        source.delete()
    }

    @Test fun olderImageCopyMustNotReplaceNewerCopyOrLeaveOriginal() {
        val context = RuntimeEnvironment.getApplication()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val source = File(context.cacheDir, "stale-copy.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val image = ImageObjectData(1L, 0, 1L, source.path, 0f, 0f, 10f, 10f)
        val request = CanvasClipboardCopyRequest()
        val writer = CanvasClipboardWriter(context)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val copying = executor.submit<Result<ImageObjectData>> { runBlocking { writer.writeImage(1L, image, null, request) } }
            assertTrue(PausedImageProvider.prepared.await(5, TimeUnit.SECONDS))
            CanvasClipboardCopyRequest()
            clipboard.setPrimaryClip(ClipData.newPlainText("newer strokes", "newer strokes"))
            PausedImageProvider.resume.countDown()
            val result = copying.get(5, TimeUnit.SECONDS)
            assertEquals("newer strokes", clipboard.primaryClip!!.getItemAt(0).text?.toString())
            assertTrue(result.isFailure)
            assertFalse(File(context.noBackupFilesDir, "canvas_clipboard").listFiles().orEmpty().any { it.isFile })
            assertFalse(File(context.cacheDir, "canvas_clipboard").listFiles().orEmpty().any { it.isFile })
        } finally {
            PausedImageProvider.resume.countDown()
            executor.shutdownNow()
            executor.awaitTermination(5, TimeUnit.SECONDS)
            writer.close()
            source.delete()
        }
    }
}

@Implements(value = FileProvider::class, isInAndroidSdk = false)
class PausedImageProvider {
    companion object {
        var prepared = CountDownLatch(1)
        var resume = CountDownLatch(1)
        @Implementation @JvmStatic fun getUriForFile(context: Context, authority: String, file: File): Uri {
            prepared.countDown()
            check(resume.await(5, TimeUnit.SECONDS))
            return Uri.parse("content://clipboard-test/snapshot?path=${Uri.encode(file.absolutePath)}")
        }
    }
}
