// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.RectF
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * PR5 review, item 1. Inserting a page no longer rewrites the legacy strokes, so the old first
 * page's ink keeps page index 0. The preview is painted from the legacy content with the real Ink
 * renderer: math saved on a blank page inserted first must preview without that ink.
 */
@LargeTest
@RunWith(AndroidJUnit4::class)
class StalePageIndexPreviewDeviceTest {
    private lateinit var context: Context
    private lateinit var fileStore: NoteContentFileStore
    private lateinit var strokeManager: StrokeManager
    private lateinit var repository: NoteContentRepository
    private val branch = DEFAULT_NOTE_BRANCH_ID
    private val noteIds = mutableListOf<Long>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        fileStore = NoteContentFileStore(context)
        strokeManager = StrokeManager()
        repository = NoteContentRepository(context, strokeManager)
    }

    @After
    fun tearDown() {
        noteIds.forEach(fileStore::deleteNoteFiles)
    }

    private suspend fun newNote(): Pair<Long, PageContentData> {
        val noteId = (System.nanoTime() and Long.MAX_VALUE) + noteIds.size
        noteIds += noteId
        repository.loadNote(noteId, branch)
        return noteId to repository.loadPageContents(noteId, branch).single()
    }

    private suspend fun addInk(noteId: Long, page: PageContentData) {
        repository.appendMutations(noteId, (0 until 12).map { i ->
            BranchNoteMutation(
                branch, OpType.ADD,
                requireNotNull(strokeManager.buildStrokeFromData(StrokeData(
                    id = i + 1,
                    points = (0..10).map { PointData(100f + it * 30f, 80f + i * 80f, 1f, 1L + it) },
                    color = 0xFF000000.toInt(), width = 12f, toolType = 0,
                    pageIndex = page.pageIndex, pageId = page.pageId,
                    coordinateSpace = StrokeCoordinateSpace.PageLocal,
                ))),
            )
        })
    }

    private fun math(pageId: Long) = MathWidget(
        id = 9_001L,
        geoObjects = listOf(GeoObject.Point(x = 50.0, y = 50.0, radius = 18f, color = Color.RED)),
        bounds = RectF(40f, 40f, 400f, 400f),
        storageRole = MathWidgetStorageRole.NOTE_PAGE,
        notePageId = pageId,
        pageIndex = notePageIndexToStoredMathPageIndex(0),
    )

    private fun pixels(result: NotePreviewGenerationResult): IntArray {
        assertTrue("preview not generated: $result", result is NotePreviewGenerationResult.Generated)
        val bitmap = requireNotNull(BitmapFactory.decodeFile(File((result as NotePreviewGenerationResult.Generated).path).path))
        return try {
            IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun mathOnABlankPageInsertedFirstPreviewsWithoutTheOldFirstPagesInk() = runBlocking {
        // The same math alone on a first page: what the preview should be.
        val (referenceId, referencePage) = newNote()
        val expected = pixels(repository.saveMathWidgets(referenceId, branch, 0, listOf(math(referencePage.pageId))))

        // The comparison must be able to see ink: the same math with ink on its page differs.
        val (inkedId, inkedPage) = newNote()
        addInk(inkedId, inkedPage)
        val withInk = pixels(repository.saveMathWidgets(inkedId, branch, 0, listOf(math(inkedPage.pageId))))
        assertFalse("ink on the first page must change the preview", expected.contentEquals(withInk))

        val (noteId, oldFirstPage) = newNote()
        addInk(noteId, oldFirstPage)
        val inserted = requireNotNull(requireNotNull(repository.addStandardPage(noteId, branch, 0)).affectedPageId)
        assertEquals(listOf(inserted, oldFirstPage.pageId), repository.loadPageContents(noteId, branch).map { it.pageId })
        val preview = pixels(repository.saveMathWidgets(noteId, branch, 0, listOf(math(inserted))))

        val differing = expected.indices.count { expected[it] != preview[it] }
        assertEquals("the old first page's ink is in the preview of the inserted page", 0, differing)
    }
}
