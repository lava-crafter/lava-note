// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.DocumentPageSnapshot
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.OpType
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** The thumbnail of a page the editor has not loaded shows the page's ink, with the real renderer and storage. */
class StoredPageThumbnailDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val branch = DEFAULT_NOTE_BRANCH_ID
    private val noteId = System.nanoTime() and Long.MAX_VALUE
    private val strokeManager = StrokeManager()
    private lateinit var fileStore: NoteContentFileStore
    private lateinit var repository: NoteContentRepository
    private lateinit var pages: List<PageContentData>

    @Before
    fun setUp() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        fileStore = NoteContentFileStore(context)
        repository = NoteContentRepository(context, strokeManager)
        repository.loadNote(noteId, branch)
        repository.addStandardPage(noteId, branch)
        repository.addStandardPage(noteId, branch)
        pages = repository.loadPageContents(noteId, branch).sortedBy { it.pageIndex }
        assertEquals(3, pages.size)
        repository.appendMutations(noteId, listOf(pages[0], pages[2]).flatMapIndexed { index, page -> ink(page, firstId = 1 + index * 20) }
            .map { BranchNoteMutation(branch, OpType.ADD, it) })
    }

    @After
    fun tearDown() {
        fileStore.deleteNoteFiles(noteId)
    }

    @Test
    fun aPageThatIsNotLoadedShowsItsInkAndKeepsThePictureWhenItIsLoaded() {
        var loaded by mutableStateOf<DocumentPageSnapshot?>(null)
        val drawing = DrawingData()
        val shown = mutableMapOf<Long, Bitmap?>()
        val layout = PageLayout.build(pages, 794f, 1123f, 20f)
        compose.setContent {
            val source = PageThumbnailSource(
                noteId = noteId, branchId = branch, pageLayout = layout, pageContents = pages,
                loadedPageIds = setOfNotNull(loaded?.pageId), drawingData = drawing, imageObjects = emptyList(),
                mathWidgets = emptyList(), mathRenderConfig = MathRenderConfig.Default, canvasConfig = CanvasConfig(),
                noteContentFileStore = fileStore, reader = repository,
            )
            pages.forEach { page ->
                shown[page.pageId] = rememberPageThumbnail(source, requireNotNull(layout.pageSpecById(page.pageId)), widthPx = 240)
            }
        }
        compose.waitUntil(20_000L) { pages.all { shown[it.pageId] != null } }
        assertTrue("first page", darkPixels(shown.getValue(pages[0].pageId)) > 100)
        assertEquals("the page without ink", 0, darkPixels(shown.getValue(pages[1].pageId)))
        assertTrue("last page", darkPixels(shown.getValue(pages[2].pageId)) > 100)

        val before = shown.getValue(pages[2].pageId)
        val page = runBlocking { repository.loadPage(noteId, branch, 2) }
        compose.runOnIdle {
            synchronized(drawing.lock) { drawing.strokes.addAll(page.strokes) }
            loaded = page
        }
        compose.mainClock.advanceTimeBy(2 * PageThumbnail.SETTLE_MILLIS)
        compose.waitForIdle()
        Thread.sleep(500)
        compose.runOnIdle { assertSame("loading the page is no change to it", before, shown.getValue(pages[2].pageId)) }
    }

    private fun ink(page: PageContentData, firstId: Int): List<Stroke> = (0 until 12).map { i ->
        requireNotNull(strokeManager.buildStrokeFromData(StrokeData(
            id = firstId + i,
            points = (0..10).map { PointData(100f + it * 30f, 80f + i * 80f, 1f, 1L + it) },
            color = Color.BLACK, width = 12f, toolType = 0,
            pageIndex = page.pageIndex, pageId = page.pageId,
            coordinateSpace = StrokeCoordinateSpace.PageLocal,
        )))
    }

    private fun darkPixels(bitmap: Bitmap?): Int {
        val picture = requireNotNull(bitmap)
        val pixels = IntArray(picture.width * picture.height)
        picture.getPixels(pixels, 0, picture.width, 0, 0, picture.width, picture.height)
        return pixels.count { Color.red(it) < 128 }
    }
}
