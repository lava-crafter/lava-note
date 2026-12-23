// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import androidx.compose.ui.unit.IntSize
import com.lavacrafter.notes.data.DocumentPageSnapshot
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.StoredPage
import com.lavacrafter.notes.data.StoredPageVersion
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.model.CanvasConfig
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PageThumbnailTest {
    private val cache = PageThumbnailCache(1024 * 1024)
    private val key = PageThumbnailKey(1L, "main", 7L, 10)
    private val page = FakePage()

    @Test
    fun aLoadedPageIsDrawnAgainOnlyWhenItsOwnContentChanged() = runTest {
        val thumbnail = PageThumbnail(key, cache)
        thumbnail.update(page)
        val first = thumbnail.bitmap
        assertEquals(listOf("loaded"), page.drawn)

        // Another page was edited.
        page.generation++
        thumbnail.update(page)
        assertEquals(1, page.drawn.size)
        assertSame(first, thumbnail.bitmap)

        page.mark++
        thumbnail.update(page)
        assertEquals(listOf("loaded", "loaded"), page.drawn)
    }

    @Test
    fun aPageThatIsNotLoadedIsDrawnFromStorageAndAgainOnlyAfterAWriteToIt() = runTest {
        page.isLoaded = false
        val thumbnail = PageThumbnail(key, cache)
        thumbnail.update(page)
        assertEquals(listOf("stored"), page.drawn)

        thumbnail.update(page)
        assertEquals("nothing was written", 0, page.versionReads)

        page.generation++
        thumbnail.update(page)
        thumbnail.update(page)
        assertEquals("another page was written", 1, page.versionReads)
        assertEquals(1, page.drawn.size)

        page.write()
        thumbnail.update(page)
        assertEquals(listOf("stored", "stored"), page.drawn)
    }

    @Test
    fun scrollingTheCanvasPastAPageDoesNotDrawItAgain() = runTest {
        page.isLoaded = false
        val thumbnail = PageThumbnail(key, cache)
        thumbnail.update(page)

        page.isLoaded = true
        thumbnail.update(page)
        page.isLoaded = false
        page.generation++
        thumbnail.update(page)
        assertEquals(listOf("stored"), page.drawn)

        // Loaded again as new objects.
        page.isLoaded = true
        page.mark++
        thumbnail.update(page)
        assertEquals(listOf("stored"), page.drawn)
    }

    @Test
    fun anEditSavedAsThePageLeavesKeepsThePictureDrawnOfIt() = runTest {
        val thumbnail = PageThumbnail(key, cache)
        thumbnail.update(page)
        page.mark++
        thumbnail.update(page)
        page.write()
        page.isLoaded = false
        thumbnail.update(page)
        assertEquals(listOf("loaded", "loaded"), page.drawn)

        page.write()
        thumbnail.update(page)
        assertEquals("stored", page.drawn.last())
    }

    @Test
    fun anEditWhosePictureWasNotDrawnYetIsDrawnFromStorageWhenThePageLeaves() = runTest {
        val thumbnail = PageThumbnail(key, cache)
        thumbnail.update(page)
        page.mark++
        val waiting = launch { thumbnail.update(page) }
        runCurrent()
        waiting.cancel()
        page.write()
        page.isLoaded = false
        thumbnail.update(page)
        assertEquals(listOf("loaded", "stored"), page.drawn)
    }

    @Test
    fun aPageLetGoWhileItsRowWaitsIsDrawnFromStorageAndNotAsABlankPage() = runTest {
        val thumbnail = PageThumbnail(key, cache)
        val waiting = launch { thumbnail.update(page) }
        runCurrent()
        page.isStillLoaded = false
        waiting.join()
        assertEquals(emptyList<String>(), page.drawn)

        page.isLoaded = false
        thumbnail.update(page)
        assertEquals(listOf("stored"), page.drawn)
    }

    @Test
    fun aPageThatShowsMoreOnceLoadedIsDrawnAgain() = runTest {
        page.isLoaded = false
        val thumbnail = PageThumbnail(key, cache)
        thumbnail.update(page)

        // An embed of the next page overhangs this one; the page's own files are the same.
        page.isLoaded = true
        page.contentMark++
        thumbnail.update(page)
        assertEquals(listOf("stored", "loaded"), page.drawn)
    }

    @Test
    fun aWriteRightAfterTheVersionWasReadIsNotTakenForIt() = runTest {
        page.isLoaded = false
        val thumbnail = PageThumbnail(key, cache)
        thumbnail.update(page)
        page.generation++
        page.afterVersionRead = {
            page.afterVersionRead = {}
            page.write()
        }
        thumbnail.update(page)
        thumbnail.update(page)
        assertEquals(listOf("stored", "stored"), page.drawn)
    }

    @Test
    fun aPageShownAgainStartsWithItsLastPicture() = runTest {
        PageThumbnail(key, cache).update(page)
        val again = PageThumbnail(key, cache)
        assertNotNull(again.bitmap)
        again.update(page)
        assertEquals(1, page.drawn.size)

        // Edited while its row was scrolled away.
        page.mark++
        val later = PageThumbnail(key, cache)
        assertNotNull(later.bitmap)
        later.update(page)
        assertEquals(2, page.drawn.size)
    }

    @Test
    fun anotherPaperIsDrawnAndAPageThatOnlyPassesByIsNot() = runTest {
        val thumbnail = PageThumbnail(key, cache)
        thumbnail.update(page)
        page.look = page.look.copy(size = IntSize(10, 20))
        thumbnail.update(page)
        assertEquals(2, page.drawn.size)

        val passing = PageThumbnail(key.copy(pageId = 8L), cache)
        page.isLoaded = false
        val job = launch { passing.update(page) }
        advanceTimeBy(PageThumbnail.SETTLE_MILLIS - 1)
        job.cancel()
        runCurrent()
        assertEquals(0, page.reads)
        assertNull(passing.bitmap)
    }

    @Test
    fun aPageThatCannotBeReadKeepsWhatItShowsAndIsTriedAgain() = runTest {
        page.isLoaded = false
        val thumbnail = PageThumbnail(key, cache)
        thumbnail.update(page)
        val shown = thumbnail.bitmap
        page.write()
        page.failure = IOException("damaged")
        thumbnail.update(page)
        assertSame(shown, thumbnail.bitmap)

        page.failure = null
        thumbnail.update(page)
        assertEquals(2, page.drawn.size)
    }

    @Test
    fun aPageLetGoBeforeItsRowLooksIsNotTakenForItsEmptyPicture() = runTest {
        PageThumbnail(key, cache).update(page)
        // Let go, its mark is that of the empty page drawn before.
        page.isStillLoaded = false
        val row = PageThumbnail(key, cache)
        row.update(page)
        page.isLoaded = false
        row.update(page)
        assertEquals(listOf("loaded", "stored"), page.drawn)
    }

    @Test
    fun theCacheIsBoundedAndLetsGoWhenMemoryIsShort() {
        val small = PageThumbnailCache(3 * 400)
        for (id in 1L..5L) small[key.copy(pageId = id)] = DrawnPageThumbnail(bitmap(), page.look, contentMark = 0L)
        assertEquals(listOf(3L, 4L, 5L), (1L..5L).filter { small[key.copy(pageId = it)] != null })
        small.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertNotNull(small[key.copy(pageId = 5L)])
        small.trimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertNull(small[key.copy(pageId = 5L)])
    }

    private fun bitmap(): Bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)

    private inner class FakePage : PageThumbnailPage {
        override var look = PageThumbnailLook(PageContentData(pageId = 7L), IntSize(10, 10), MathRenderConfig.Default, CanvasConfig())
        override var isLoaded = true
        var mark = 1L
        var generation = 1L
        private var writes = 1
        var versionReads = 0
        var reads = 0
        var failure: Exception? = null
        val drawn = mutableListOf<String>()

        fun write() {
            generation++
            writes++
        }

        private fun version() = StoredPageVersion(generation, "writes $writes")

        override fun loadedMark() = mark
        /** False once the editor let go of the page, before the row hears of it. */
        var isStillLoaded = true
        var contentMark = 1L
        override fun loadedContent() = if (isStillLoaded) DocumentPageSnapshot(pageIndex = LOADED) else null
        override fun contentMark(content: DocumentPageSnapshot) = if (content.pageIndex == LOADED) contentMark else 1L
        override fun writeGeneration() = generation
        /** Runs after the version was read, as another writer could. */
        var afterVersionRead: () -> Unit = {}
        override suspend fun storedVersion() = version().also {
            versionReads++
            afterVersionRead()
        }
        override suspend fun readStored(): StoredPage {
            reads++
            failure?.let { throw it }
            return StoredPage(DocumentPageSnapshot(pageIndex = STORED), version())
        }

        override suspend fun draw(content: DocumentPageSnapshot): Bitmap {
            drawn += if (content.pageIndex == LOADED) "loaded" else "stored"
            return bitmap()
        }
    }

    private companion object {
        const val LOADED = 0
        const val STORED = 1
    }
}
