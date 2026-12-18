// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalSerializationApi::class)
class PageStoreDeviceIntegrationTest {
    private lateinit var context: Context
    private lateinit var fileStore: NoteContentFileStore
    private lateinit var strokeManager: StrokeManager
    private lateinit var repository: NoteContentRepository
    private var noteId: Long = 0L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        fileStore = NoteContentFileStore(context)
        strokeManager = StrokeManager()
        repository = NoteContentRepository(context, strokeManager)
        noteId = System.nanoTime() and Long.MAX_VALUE
    }

    @After
    fun tearDown() {
        fileStore.deleteNoteFiles(noteId)
    }

    @Test
    fun pageOnlyReadSurvivesCorruptUnrequestedShard() = runBlocking {
        val pages = createTwoPages()
        repository.appendMutations(
            noteId,
            listOf(strokeData(1, pages[0]), strokeData(2, pages[1])).map { BranchNoteMutation(DEFAULT_NOTE_BRANCH_ID, OpType.ADD, requireNotNull(strokeManager.buildStrokeFromData(it))) },
        )

        assertEquals(listOf(1), repository.loadPage(noteId, DEFAULT_NOTE_BRANCH_ID, 0).strokes.map { it.id })
        val otherPageDirectory = File(fileStore.branchPageShardsDir(noteId, DEFAULT_NOTE_BRANCH_ID), pages[1].pageId.toString())
        val otherSnapshot = otherPageDirectory.walkTopDown().first { it.name == "strokes.snapshot" }
        otherSnapshot.writeText("corrupt-unrequested-page")

        val pageZero = repository.loadPage(noteId, DEFAULT_NOTE_BRANCH_ID, 0)
        assertEquals(pages[0].pageId, pageZero.pageId)
        assertEquals(listOf(1), pageZero.strokes.map { it.id })
    }

    @Test
    fun crossPageMoveRemoveAndClearRecoverFromPageShards() = runBlocking {
        val pages = createTwoPages()
        repository.appendMutations(
            noteId,
            listOf(strokeData(1, pages[0]), strokeData(2, pages[0])).map { BranchNoteMutation(DEFAULT_NOTE_BRANCH_ID, OpType.ADD, requireNotNull(strokeManager.buildStrokeFromData(it))) },
        )
        repository.loadPage(noteId, DEFAULT_NOTE_BRANCH_ID, 0)

        val moved = requireNotNull(strokeManager.buildStrokeFromData(strokeData(1, pages[1])))
        repository.appendMutations(
            noteId,
            listOf(BranchNoteMutation(DEFAULT_NOTE_BRANCH_ID, OpType.ADD, moved)),
        )
        assertEquals(listOf(2), repository.loadPage(noteId, DEFAULT_NOTE_BRANCH_ID, 0).strokes.map { it.id })
        assertEquals(listOf(1), repository.loadPage(noteId, DEFAULT_NOTE_BRANCH_ID, 1).strokes.map { it.id })

        val afterClear = requireNotNull(strokeManager.buildStrokeFromData(strokeData(3, pages[1])))
        repository.appendMutations(
            noteId,
            listOf(
                BranchNoteMutation(DEFAULT_NOTE_BRANCH_ID, OpType.REMOVE_MANY, targetIds = listOf(2)),
                BranchNoteMutation(DEFAULT_NOTE_BRANCH_ID, OpType.CLEAR),
                BranchNoteMutation(DEFAULT_NOTE_BRANCH_ID, OpType.ADD, afterClear),
            ),
        )
        assertTrue(repository.loadPage(noteId, DEFAULT_NOTE_BRANCH_ID, 0).strokes.isEmpty())
        assertEquals(listOf(3), repository.loadPage(noteId, DEFAULT_NOTE_BRANCH_ID, 1).strokes.map { it.id })
        assertTrue(fileStore.branchPageManifestFile(noteId, DEFAULT_NOTE_BRANCH_ID).isFile)
        assertFalse(fileStore.branchPageShardsDir(noteId, DEFAULT_NOTE_BRANCH_ID).listFiles().isNullOrEmpty())
    }

    private suspend fun createTwoPages(): List<PageContentData> {
        val first = repository.loadPageContents(noteId).single()
        val second = requireNotNull(repository.addStandardPage(noteId)).pageContents.last()
        return listOf(first, second)
    }

    private fun strokeData(id: Int, page: PageContentData) = StrokeData(
        id = id,
        points = listOf(
            PointData(id.toFloat(), 1f, 1f, 1L),
            PointData(id.toFloat() + 3f, 4f, 1f, 2L),
        ),
        color = 0xFF000000.toInt(),
        width = 4f,
        toolType = 0,
        pageIndex = page.pageIndex,
        pageId = page.pageId,
        coordinateSpace = StrokeCoordinateSpace.PageLocal,
    )
}
