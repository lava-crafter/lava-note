// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.clipboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import com.lavacrafter.notes.data.ImageCropRect
import com.lavacrafter.notes.data.ImageObjectData
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** #157: our own clipboard snapshot pastes as the app image; a publish deletes every other top-level file in canvas_clipboard (subdirectories are kept). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [ClipboardFileProvider::class], instrumentedPackages = ["androidx.core.content"])
class OwnSnapshotPasteTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val clipboard get() = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private lateinit var source: File
    private lateinit var image: ImageObjectData

    @Before fun setUp() {
        source = File(context.cacheDir, "own-snapshot-source.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        image = ImageObjectData(1L, 0, 1L, source.path, 0f, 0f, 10f, 10f)
    }

    @After fun tearDown() {
        source.delete()
        File(context.cacheDir, "canvas_clipboard").deleteRecursively()
        clipboard.clearPrimaryClip()
    }

    @Test fun ownSnapshotSwapsForAppImageEvenWhenItsClipTimeIsNewer() {
        val own = Uri.parse("content://own/snapshot")
        val copied = PasteCandidate.AppImage(image.copy(crop = ImageCropRect(left = 0.25f)), copiedAtMillis = 100L)
        val system = PasteCandidate.SystemImage(own, copiedAtMillis = 500L)
        val chosen = choosePasteCandidate(system, copied) { if (it == own) copied else null }
        assertSame(copied, chosen)
    }

    @Test fun foreignSystemImageStillCompetesByTime() {
        val foreign = PasteCandidate.SystemImage(Uri.parse("content://other/image"), copiedAtMillis = 500L)
        val app = PasteCandidate.AppElements(copiedAtMillis = 100L)
        assertSame(foreign, choosePasteCandidate(foreign, app) { null })
        assertSame(app, choosePasteCandidate(foreign.copy(copiedAtMillis = 50L), app) { null })
    }

    @Test fun elementsCopiedAfterOwnSnapshotWin() {
        val own = Uri.parse("content://own/snapshot")
        val ownImage = PasteCandidate.AppImage(image, copiedAtMillis = 100L)
        val elements = PasteCandidate.AppElements(copiedAtMillis = 101L)
        val system = PasteCandidate.SystemImage(own, copiedAtMillis = 100L)
        assertSame(elements, choosePasteCandidate(system, elements) { ownImage })
    }

    @Test fun writerRecognizesOnlyItsPublishedSnapshotWhileOriginalIsHeld() {
        CanvasClipboardWriter(context).use { writer ->
            val copied = runBlocking { writer.writeImage(1L, image, null) }.getOrThrow()
            val uri = requireNotNull(clipboard.primaryClip).getItemAt(0).uri
            val own = requireNotNull(writer.ownSnapshotImage(uri))
            assertEquals(copied, own.image)
            assertTrue(File(own.image.sourcePath).isFile)
            assertNull(writer.ownSnapshotImage(Uri.parse("content://other/image")))

            clipboard.setPrimaryClip(ClipData.newPlainText("other", "other"))
            writer.onPrimaryClipChanged()
            assertNull("original released once the clipboard moves on", writer.ownSnapshotImage(uri))
        }
    }

    @Test fun publishDeletesEveryOtherFileButKeepsSubdirectories() {
        val directory = File(context.cacheDir, "canvas_clipboard").apply { mkdirs() }
        val stray = File(directory, "left-over.png").apply { writeBytes(byteArrayOf(9)) }
        val fixture = File(directory, "e2e/device-e2e-source.png").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(9)) }
        CanvasClipboardWriter(context).use { writer ->
            runBlocking { writer.writeImage(1L, image, null) }.getOrThrow()
            val first = directory.listFiles().orEmpty().single { it.isFile }
            assertFalse("stray files are cleaned up", stray.exists())
            runBlocking { writer.writeImage(1L, image, null) }.getOrThrow()
            assertFalse("older snapshot is cleaned up", first.exists())
            assertTrue("test fixtures live in a subdirectory and are kept", fixture.isFile)
            assertEquals(1, directory.listFiles().orEmpty().count { it.isFile })
        }
    }

    @Test fun supersededPublishedCopyStillPastesAsAppImageWhenNewerCopyFails() {
        CanvasClipboardWriter(context).use { writer ->
            val first = CanvasClipboardCopyRequest()
            val copied = runBlocking { writer.writeImage(1L, image, null, first) }.getOrThrow()
            val uri = requireNotNull(clipboard.primaryClip).getItemAt(0).uri
            val second = CanvasClipboardCopyRequest()
            first.complete { throw AssertionError("superseded copy must not be accepted") }
            val missing = image.copy(sourcePath = File(context.cacheDir, "missing-source.png").path)
            assertTrue(runBlocking { writer.writeImage(1L, missing, null, second) }.isFailure)
            val own = requireNotNull(writer.ownSnapshotImage(uri))
            assertEquals(copied, own.image)
            assertTrue(File(copied.sourcePath).isFile)
        }
    }

    @Test fun canvasSharesOneWriterPerProcess() {
        assertSame(CanvasClipboardWriter.shared(context), CanvasClipboardWriter.shared(context))
    }
}
