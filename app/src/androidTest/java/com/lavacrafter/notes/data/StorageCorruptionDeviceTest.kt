// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On a real device: damage is repaired or isolated with real Ink building the page models,
 * which host tests cannot do (they check strokes only at the data level). Pass/fail checks.
 */
@LargeTest
@RunWith(AndroidJUnit4::class)
class StorageCorruptionDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val fileStore = NoteContentFileStore(context)
    private val branch = DEFAULT_NOTE_BRANCH_ID
    private val noteIds = mutableListOf<Long>()
    private lateinit var strokeManager: StrokeManager

    @Before
    fun setUp() {
        strokeManager = StrokeManager()
    }

    @After
    fun tearDown() {
        noteIds.forEach(fileStore::deleteNoteFiles)
    }

    private fun repository() = NoteContentRepository(context, strokeManager)

    /** Two pages; [perPage] strokes on each, ids 1.. on the first and 101.. on the second. */
    private suspend fun noteWithInk(perPage: Int = 8): Triple<Long, PageContentData, PageContentData> {
        val id = System.nanoTime() and Long.MAX_VALUE
        noteIds += id
        val repo = repository()
        repo.loadPageContents(id)
        repo.loadNote(id, branch)
        repo.addStandardPage(id, branch, null)
        val pages = repo.loadPageContents(id, branch).sortedBy { it.pageIndex }
        repo.appendMutations(id, (1..perPage).map { add(it, pages[0]) } + (101 until 101 + perPage).map { add(it, pages[1]) })
        return Triple(id, pages[0], pages[1])
    }

    private fun add(id: Int, page: PageContentData) = BranchNoteMutation(branch, OpType.ADD, stroke(id, page))

    private fun stroke(id: Int, page: PageContentData): Stroke = requireNotNull(
        strokeManager.buildStrokeFromData(
            StrokeData(
                id = id,
                points = (0..12).map { PointData(100f + it * 30f, 50f + (id % 100) * 20f + (it % 3), 1f, 1L + it) },
                color = 0xFF000000.toInt(), width = 4f, toolType = 0,
                pageIndex = page.pageIndex, pageId = page.pageId,
                coordinateSpace = StrokeCoordinateSpace.PageLocal,
            ),
        ),
    )

    private fun shard(noteId: Long, pageId: Long, name: String): File {
        val pageDir = File(fileStore.branchPageShardsDir(noteId, branch), pageId.toString())
        val generation = pageDir.listFiles().orEmpty().single { it.isDirectory && it.name.startsWith("g") }
        return File(generation, name)
    }

    /** A whole record, checksum included, that does not decode: corruption, not a torn tail. */
    private fun appendUndecodableRecord(file: File) {
        OperationLog("garbage", encode = { bytes: ByteArray -> bytes }, decode = { it }).append(file, listOf(ByteArray(5) { 0x7f }))
    }

    /** Page states and the stroke ids of each ready page, read by a fresh repository (a new process). */
    private suspend fun open(noteId: Long, vararg pageIds: Long): Map<Long, Any> {
        val session = repository().openDocumentSession(noteId, branch)
        try {
            val result = session.updateDemand(
                DocumentPageDemand("device", pageIds.toSet(), motion = DocumentViewportMotion.PowerSaver, adjacentPageCount = 0),
            )
            return result.states.filterKeys { it in pageIds }.mapValues { (_, state) ->
                when (state) {
                    is DocumentPageState.Ready -> state.snapshot.strokes.map(Stroke::id).sorted()
                    is DocumentPageState.Failed -> "Failed: ${state.cause}"
                    else -> state::class.simpleName.orEmpty()
                }
            }
        } finally {
            session.close()
        }
    }

    private fun quarantineReasons(noteId: Long): List<String> =
        fileStore.quarantineDir(noteId).list().orEmpty().map { it.substringAfter('-').substringBefore('-') }.sorted()

    /** The snapshot before the last compaction is kept: only what that compaction folded in is lost. */
    @Test
    fun damagedSnapshotFallsBackToTheOneBeforeTheLastCompaction() = runBlocking {
        val (noteId, first, second) = noteWithInk()
        repository().compact(noteId, branch, emptyList()) // ink now lives in strokes.snapshot
        repository().appendMutations(noteId, listOf(add(109, second), add(110, second)))
        repository().compact(noteId, branch, emptyList())
        shard(noteId, second.pageId, "strokes.snapshot").writeText("not a snapshot")

        val states = open(noteId, first.pageId, second.pageId)

        assertEquals(mapOf(first.pageId to (1..8).toList(), second.pageId to (101..108).toList()), states)
        assertEquals(listOf("page"), quarantineReasons(noteId))
    }

    @Test
    fun aSnapshotWithoutAnEarlierOneComesBackWithoutItsInk() = runBlocking {
        val (noteId, first, second) = noteWithInk()
        // The only compaction: the snapshot it replaced held nothing.
        repository().compact(noteId, branch, emptyList())
        shard(noteId, second.pageId, "strokes.snapshot").writeText("not a snapshot")
        // The legacy files are not read for a branch with a page store.
        fileStore.branchSnapshotFile(noteId, branch).writeText("not a legacy snapshot")

        val states = open(noteId, first.pageId, second.pageId)

        assertEquals(mapOf(first.pageId to (1..8).toList(), second.pageId to emptyList<Int>()), states)
        assertEquals(listOf("page"), quarantineReasons(noteId))
    }

    @Test
    fun corruptPageLogRefusesTheAppendAndTheRebuildKeepsEveryStroke() = runBlocking {
        val (noteId, first, second) = noteWithInk()
        appendUndecodableRecord(shard(noteId, second.pageId, "strokes.ops"))

        repository().appendMutations(noteId, listOf(add(109, second)))

        assertEquals(
            mapOf(first.pageId to (1..8).toList(), second.pageId to (101..109).toList()),
            open(noteId, first.pageId, second.pageId),
        )
        assertTrue(!fileStore.branchPageLegacySyncFile(noteId, branch).exists())
    }

    @Test
    fun corruptLegacyLogIsRepairedFromThePageStore() = runBlocking {
        val (noteId, first, second) = noteWithInk()
        appendUndecodableRecord(fileStore.branchOperationFile(noteId, branch))

        repository().appendMutations(noteId, listOf(add(9, first)))

        assertEquals(
            mapOf(first.pageId to (1..9).toList(), second.pageId to (101..108).toList()),
            open(noteId, first.pageId, second.pageId),
        )
        val legacy = StrokeBranchStore(fileStore, StrokeManager(), kotlinx.serialization.protobuf.ProtoBuf)
            .readMergedStrokeData(noteId, branch).keys.sorted()
        assertEquals((1..9).toList() + (101..108).toList(), legacy)
        assertEquals(listOf("legacy"), quarantineReasons(noteId))
    }
}
