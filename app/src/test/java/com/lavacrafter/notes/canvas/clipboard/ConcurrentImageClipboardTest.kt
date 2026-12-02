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
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowClipboardManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [PausingClipboard::class, ClipboardFileProvider::class],
    instrumentedPackages = ["androidx.core.content"])
class ConcurrentImageClipboardTest {
    @Test fun olderCopyCannotCleanUpSnapshotPublishedByAnotherWriter() {
        val context = RuntimeEnvironment.getApplication()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val platform = Shadow.extract<PausingClipboard>(clipboard)
        val source = File(context.cacheDir, "concurrent-source.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val image = ImageObjectData(1L, 0, 1L, source.path, 0f, 0f, 10f, 10f)
        val first = CanvasClipboardWriter(context)
        val second = CanvasClipboardWriter(context)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val a = executor.submit<Result<ImageObjectData>> { runBlocking { first.writeImage(1L, image, null) } }
            assertTrue("first snapshot must be published", platform.firstPublished.await(5, TimeUnit.SECONDS))
            val b = executor.submit<Result<ImageObjectData>> { runBlocking { second.writeImage(1L, image, null) } }
            try { b.get(1, TimeUnit.SECONDS).getOrThrow() }
            catch (_: TimeoutException) { /* A coordinated writer waits for the first publication to finish. */ }
            finally { platform.resumeFirst.countDown() }
            a.get(5, TimeUnit.SECONDS).getOrThrow()
            b.get(5, TimeUnit.SECONDS).getOrThrow()
            val uri = requireNotNull(clipboard.primaryClip).getItemAt(0).uri
            val activeSnapshot = File(requireNotNull(uri.getQueryParameter("path")))
            assertTrue("older cleanup deleted the active system clipboard snapshot: $activeSnapshot", activeSnapshot.isFile)
            org.junit.Assert.assertArrayEquals(source.readBytes(), activeSnapshot.readBytes())
        } finally {
            platform.resumeFirst.countDown()
            executor.shutdownNow()
            executor.awaitTermination(5, TimeUnit.SECONDS)
            first.close()
            second.close()
            source.delete()
        }
    }
}

@Implements(ClipboardManager::class)
class PausingClipboard : ShadowClipboardManager() {
    val firstPublished = CountDownLatch(1)
    val resumeFirst = CountDownLatch(1)
    private val publications = AtomicInteger()

    @Implementation
    override fun setPrimaryClip(clip: ClipData) {
        super.setPrimaryClip(clip)
        if (publications.getAndIncrement() == 0) {
            firstPublished.countDown()
            check(resumeFirst.await(5, TimeUnit.SECONDS))
        }
    }
}

@Implements(value = FileProvider::class, isInAndroidSdk = false)
class ClipboardFileProvider {
    companion object {
        @Implementation
        @JvmStatic
        fun getUriForFile(context: Context, authority: String, file: File): Uri =
            Uri.parse("content://clipboard-test/snapshot?path=${Uri.encode(file.absolutePath)}")
    }
}
