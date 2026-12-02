// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.clipboard

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.ImageObjectData
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClipboardOriginalRestartPrepareTest {
    @Test fun leavesOriginalsForHostToTerminateProcess() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File(context.cacheDir, "restart-source.png")
        val bitmap = Bitmap.createBitmap(48, 32, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.GREEN)
        source.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
        val image = ImageObjectData(1L, 0, 1L, source.path, 0f, 0f, 48f, 32f)
        val copy = CanvasClipboardWriter(context).writeImage(1L, image, null).getOrThrow()
        val original = File(copy.sourcePath)
        assertEquals(File(context.noBackupFilesDir, "canvas_clipboard").canonicalFile, original.parentFile!!.canonicalFile)
        assertTrue(original.isFile)
        val legacy = File(context.filesDir, "canvas_clipboard/legacy-original.png").apply {
            parentFile!!.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }
        val marker = File(context.filesDir, "test-artifacts/clipboard-restart.json")
        marker.parentFile!!.mkdirs()
        marker.writeText(JSONObject().put("pid", Process.myPid()).put("original", original.path)
            .put("legacy", legacy.path).toString())
        source.delete()
        println("CLIPBOARD_RESTART_PREPARED pid=${Process.myPid()}")
    }
}
