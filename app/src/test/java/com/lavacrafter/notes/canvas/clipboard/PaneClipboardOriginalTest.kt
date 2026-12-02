// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.clipboard

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import com.lavacrafter.notes.data.ImageObjectData
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** #157 follow-up review: panes share one writer, so each pane holds its own lease on its original. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [ClipboardFileProvider::class], instrumentedPackages = ["androidx.core.content"])
class PaneClipboardOriginalTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val clipboard get() = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private lateinit var source: File
    private lateinit var image: ImageObjectData

    @Before fun setUp() {
        source = File(context.cacheDir, "pane-source.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        image = ImageObjectData(1L, 0, 1L, source.path, 0f, 0f, 10f, 10f)
    }

    @After fun tearDown() {
        source.delete()
        File(context.cacheDir, "canvas_clipboard").deleteRecursively()
        clipboard.clearPrimaryClip()
    }

    /** Review finding 1: a change in pane B must not free the original pane A just copied. */
    @Test fun otherPaneClearingItsClipboardKeepsThisPanesOriginal() {
        CanvasClipboardWriter(context).use { writer ->
            val paneA = AppClipboardOriginalHold(writer)
            val paneB = AppClipboardOriginalHold(writer)
            val z = copy(writer)
            paneB.follow(z)
            val x = copy(writer)
            paneA.follow(x)
            val uri = requireNotNull(clipboard.primaryClip).getItemAt(0).uri

            paneB.follow(null) // B deletes or copies strokes.

            assertTrue("A's original must survive B's change", File(x.sourcePath).isFile)
            assertNotNull("A's snapshot still pastes as the app image", writer.ownSnapshotImage(uri))
            assertFalse("B's own original goes with B's lease", File(z.sourcePath).exists())
            paneA.close()
        }
    }

    @Test fun copyInAnotherPaneKeepsThisPanesAppClipboardImagePastable() {
        CanvasClipboardWriter(context).use { writer ->
            val paneA = AppClipboardOriginalHold(writer)
            val paneB = AppClipboardOriginalHold(writer)
            val x = copy(writer)
            paneA.follow(x)
            paneB.follow(copy(writer))

            assertTrue(File(x.sourcePath).isFile)
            val lease = requireNotNull(paneA.acquire(x)) { "A can still paste its own image" }
            paneA.follow(null)
            assertTrue("a paste lease keeps the file", File(x.sourcePath).isFile)
            lease.close()
            assertFalse(File(x.sourcePath).exists())
            paneB.close()
        }
    }

    /** The `0ea117dc` contract: Delete in the pane that copied it releases the original. */
    @Test fun clearingTheCopyingPanesClipboardRetiresTheOriginal() {
        CanvasClipboardWriter(context).use { writer ->
            val pane = AppClipboardOriginalHold(writer)
            val x = copy(writer)
            pane.follow(x)
            val uri = requireNotNull(clipboard.primaryClip).getItemAt(0).uri
            pane.follow(null)
            assertFalse(File(x.sourcePath).exists())
            assertNull(writer.ownSnapshotImage(uri))
        }
    }

    /** Switching notes closes the pane, but another note can still paste the snapshot as the app image. */
    @Test fun closingAPaneKeepsTheWritersHold() {
        CanvasClipboardWriter(context).use { writer ->
            val pane = AppClipboardOriginalHold(writer)
            val x = copy(writer)
            pane.follow(x)
            val uri = requireNotNull(clipboard.primaryClip).getItemAt(0).uri
            pane.close()
            assertTrue(File(x.sourcePath).isFile)
            assertNotNull(writer.ownSnapshotImage(uri))
            AppClipboardOriginalHold(writer).follow(null) // The next note opens with an empty app clipboard.
            assertTrue(File(x.sourcePath).isFile)
        }
    }

    @Test fun ownSnapshotIsRecognizedWithoutOpeningIt() {
        CanvasClipboardWriter(context).use { writer ->
            copy(writer)
            val uri = requireNotNull(clipboard.primaryClip).getItemAt(0).uri
            assertTrue(writer.isOwnSnapshot(uri))
            assertFalse(writer.isOwnSnapshot(Uri.parse("content://other/image")))
        }
        // A missing file is unreadable, so a candidate proves the reader did not open it.
        val unreadable = Uri.fromFile(File(context.cacheDir, "missing-own-snapshot.png"))
        clipboard.setPrimaryClip(android.content.ClipData.newRawUri("own", unreadable))
        val reader = CanvasClipboardReader(context)
        assertNull(reader.currentSystemImage())
        assertNotNull(reader.currentSystemImage { it == unreadable })
    }

    @Test fun cancelledCopyNeitherPublishesNorCompletes() {
        CanvasClipboardWriter(context).use { writer ->
            val request = CanvasClipboardCopyRequest()
            request.cancel()
            val result = runBlocking { writer.writeImage(1L, image, null, request) }
            assertTrue(result.isFailure)
            assertNull(clipboard.primaryClip?.getItemAt(0)?.uri)
            request.complete { throw AssertionError("cancelled copy must not be accepted") }
        }
    }

    private fun copy(writer: CanvasClipboardWriter): ImageObjectData =
        runBlocking { writer.writeImage(1L, image, null) }.getOrThrow()
}
