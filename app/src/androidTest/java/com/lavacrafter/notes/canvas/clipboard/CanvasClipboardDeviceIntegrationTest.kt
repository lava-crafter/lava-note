// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.clipboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.core.app.ActivityScenario
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@MediumTest
class CanvasClipboardDeviceIntegrationTest {
    @Test
    fun copiedNoteImageRemainsReadableThroughSystemClipboardAfterSourceRemoval() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val originalClipResult = runCatching { clipboard.primaryClip }
        assumeTrue("Cannot read the existing clipboard without replacing it", originalClipResult.isSuccess)
        val originalClip = originalClipResult.getOrThrow()
        assumeTrue(
            "Cannot safely restore a clipboard URI this test process cannot read",
            originalClip.isRestorableBy(context),
        )
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val fileStore = NoteContentFileStore(context)
        val noteId = 9_001L
        val source = File(fileStore.ensureImageAssetsDir(noteId), "device-clipboard-source.png")
        writeTestPng(source)
        val image = ImageObjectData(
            id = 1L,
            pageIndex = 0,
            pageId = 1L,
            sourcePath = "images/${source.name}",
            xOnPage = 30f,
            yOnPage = 40f,
            width = 96f,
            height = 64f,
            intrinsicWidth = 48,
            intrinsicHeight = 32,
        )

        try {
            val result = runBlocking {
                CanvasClipboardWriter(context).writeImage(noteId, image, fileStore)
            }
            assertTrue(result.exceptionOrNull()?.stackTraceToString().orEmpty(), result.isSuccess)

            val clip = requireNotNull(clipboard.primaryClip)
            assertEquals(1, clip.itemCount)
            val uri = requireNotNull(clip.getItemAt(0).uri)
            assertTrue(uri.toString(), uri.toString().startsWith("content://${context.packageName}.clipboard-files/"))
            assertEquals("image/png", context.contentResolver.getType(uri))

            assertTrue(source.delete())
            val decoded = context.contentResolver.openInputStream(uri).use(BitmapFactory::decodeStream)
            assertNotNull(decoded)
            assertEquals(48, decoded.width)
            assertEquals(32, decoded.height)

            val candidate = CanvasClipboardReader(context).currentSystemImage()
            assertNotNull(candidate)
            assertEquals(uri, candidate?.uri)
            assertTrue(File(context.cacheDir, "canvas_clipboard").listFiles().orEmpty().any { it.length() > 0L })
        } finally {
            fileStore.deleteNoteFiles(noteId)
            if (originalClip != null) {
                clipboard.setPrimaryClip(originalClip)
            } else {
                clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            }
            scenario.close()
        }
    }

    private fun writeTestPng(file: File) {
        val bitmap = Bitmap.createBitmap(48, 32, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.argb(180, 20, 140, 220))
        file.outputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        }
        bitmap.recycle()
    }

    private fun ClipData?.isRestorableBy(context: Context): Boolean =
        this == null || (0 until itemCount).all { index ->
            val item = getItemAt(index)
            listOfNotNull(item.uri, item.intent?.data).all { uri ->
                context.checkUriPermission(
                    uri,
                    Process.myPid(),
                    Process.myUid(),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                ) == PackageManager.PERMISSION_GRANTED
            }
        }
}
