// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.clipboard

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.data.ImageObjectData
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConcurrentImageClipboardDeviceTest {
    @Test fun simultaneousCopiesFromTwoWritersKeepActiveSystemSnapshotReadable() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val sources = listOf(source(context, Color.RED), source(context, Color.GREEN))
        val writers = listOf(CanvasClipboardWriter(context), CanvasClipboardWriter(context))
        try {
            instrumentation.waitForIdleSync()
            val focusDeadline = SystemClock.uptimeMillis() + 5_000
            var focused = false
            while (!focused && SystemClock.uptimeMillis() < focusDeadline) {
                scenario.onActivity { focused = it.hasWindowFocus() }
                if (!focused) SystemClock.sleep(20)
            }
            assertTrue("foreground window focus is required for clipboard reads", focused)
            repeat(100) { iteration ->
                val ready = CountDownLatch(2)
                val start = CountDownLatch(1)
                val copies = writers.mapIndexed { index, writer ->
                    async(Dispatchers.IO) {
                        ready.countDown()
                        check(start.await(5, TimeUnit.SECONDS))
                        writer.writeImage(1L, ImageObjectData(index.toLong() + 1, 0, 1L,
                            sources[index].path, 0f, 0f, 64f, 48f, 64, 48), null)
                    }
                }
                try { assertTrue("both copies must be ready", ready.await(5, TimeUnit.SECONDS)) }
                finally { start.countDown() }
                val results = copies.map { it.await() }
                val clip = clipboard.primaryClip
                assertNotNull("iteration $iteration: active clip missing; copies=${results.map { it.exceptionOrNull() }}", clip)
                requireNotNull(clip)
                val uri = requireNotNull(clip.getItemAt(0).uri)
                val bitmap = runCatching {
                    context.contentResolver.openInputStream(uri).use(BitmapFactory::decodeStream)
                }.getOrNull()
                assertNotNull("iteration $iteration: active clipboard URI must remain readable: $uri", bitmap)
                requireNotNull(bitmap)
                try {
                    assertEquals(64, bitmap.width)
                    assertEquals(48, bitmap.height)
                    assertTrue(bitmap.getPixel(0, 0) in listOf(Color.RED, Color.GREEN))
                } finally { bitmap.recycle() }
                results.forEach { assertTrue("iteration $iteration: ${it.exceptionOrNull()}", it.isSuccess) }
            }
        } finally {
            writers.forEach { it.close() }
            sources.forEach { it.delete() }
            scenario.close()
        }
    }

    private fun source(context: Context, color: Int): File {
        val file = File.createTempFile("concurrent-clipboard-", ".png", context.cacheDir)
        val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
        return file
    }
}
