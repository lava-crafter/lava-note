// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.OpType
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import java.util.UUID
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** D4, D6: what a copy or delete leaves in the page store beyond what the model compares. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class PageDeleteCopyTest {
    private lateinit var lab: StorageLab
    private lateinit var state: ModelState
    private val store get() = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf)

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        lab.initializeNote()
        lab.activatePageStore()
        state = ModelState(lab.observe().pages, emptyMap())
    }

    @After
    fun tearDown() {
        lab.close()
    }

    private fun apply(vararg ops: Op) {
        val repository = lab.newRepository()
        runBlocking { ops.forEach { op -> state = op.expected(state, op.run(repository, lab, state)) } }
    }

    private fun manifest() = store.readManifest(lab.noteId, lab.branchId)

    private fun assertMatchesAfterRestart() {
        lab.activatePageStore()
        val observed = lab.observe()
        assertTrue("expected $state, found $observed", state.matches(observed))
        lab.assertPageStoreMatchesLegacy()
    }

    @Test
    fun aDeletedPageLeavesNoDirectoryIndexEntriesOrGlobalStrokes() {
        apply(AddPage(null), AddStrokes(1, listOf(1, 2)), AddStrokes(1, listOf(3), global = true), AddStrokes(0, listOf(4)), Compact)
        val deleted = state.pageAt(1)
        val pageDir = lab.pageDir(deleted).parentFile!!
        assertTrue(pageDir.isDirectory)
        val generation = manifest().storageGeneration
        apply(DeletePage(1))
        // Its global stroke and the page list change at once: a new generation.
        assertEquals("deleted with its global strokes in one step", generation + 1, manifest().storageGeneration)
        assertFalse(pageDir.exists())
        assertEquals(mapOf(4 to state.pageAt(0)), manifest().strokePageIndex)
        assertMatchesAfterRestart()
    }

    /** The legacy side replaces the last page with a new one, which has no content. */
    @Test
    fun deletingTheLastPageLeavesANewUnwrittenPage() {
        apply(AddStrokes(0, listOf(1)), ImportImage(0), SaveMath(0, listOf("a")))
        val deleted = state.pageAt(0)
        val result = runBlocking { lab.newRepository().deletePage(lab.noteId, lab.branchId, deleted) }!!
        val replacement = result.pageContents.single().pageId
        state = ModelState(listOf(replacement), emptyMap())
        assertEquals(setOf(replacement), manifest().unwrittenPageIds)
        assertFalse(lab.pageDir(deleted).parentFile!!.exists())
        assertMatchesAfterRestart()
    }

    /**
     * Undo of a cross-page move after the source page was deleted: the stroke goes back to a page
     * that is gone. The legacy log keeps that as an orphan which replaces the stroke's position on
     * the surviving page, so a rebuild has the stroke nowhere; the page store must agree.
     */
    @Test
    fun aStrokeReturnedToADeletedPageLeavesThePageItWasMovedTo() {
        apply(AddPage(null), AddStrokes(0, listOf(1)), AddStrokes(0, listOf(3), global = true))
        val source = state.pageAt(0)
        val target = state.pageAt(1)
        fun move(id: Int, pageId: Long, pageIndex: Int, space: StrokeCoordinateSpace = StrokeCoordinateSpace.PageLocal) =
            BranchNoteMutation(lab.branchId, OpType.ADD, StorageLab.stroke(id, pageId, pageIndex, space))
        runBlocking { lab.newRepository().appendMutations(lab.noteId, listOf(move(1, target, 1), move(3, target, 1))) }
        state = state.copy(strokes = state.strokes + (1 to target) + (3 to target))
        // Added after the move: a moved stroke keeps its place in the legacy order but goes last on
        // its new page in the page store, which is not what this test is about.
        apply(AddStrokes(1, listOf(2)))
        assertMatchesAfterRestart()
        apply(DeletePage(0))
        runBlocking {
            lab.newRepository().appendMutations(
                lab.noteId,
                listOf(move(1, source, 0), move(3, source, 0, StrokeCoordinateSpace.DocumentGlobal)),
            )
        }
        state = state.copy(strokes = state.strokes - 1 - 3)
        assertEquals(mapOf(2 to target), manifest().strokePageIndex)
        assertMatchesAfterRestart()
        apply(Compact)
        assertMatchesAfterRestart()
    }

    @Test
    fun aCopyOfAnUnwrittenPageIsUnwrittenAndKeepsItsGlobalStrokes() {
        apply(AddPage(null), AddStrokes(1, listOf(1), global = true))
        assertTrue(state.pageAt(1) in manifest().unwrittenPageIds)
        val generation = manifest().storageGeneration
        apply(CopyPage(1))
        assertEquals("copied without a rebuild", generation, manifest().storageGeneration)
        assertEquals(setOf(state.pageAt(1), state.pageAt(2)), manifest().unwrittenPageIds)
        assertMatchesAfterRestart()
    }

    /** The copy and the original are separate: erasing one stroke of each leaves the others. */
    @Test
    fun aCopyAndItsSourceAreErasedIndependently() {
        apply(AddStrokes(0, listOf(1, 2)), Compact, AddStrokes(0, listOf(3)), AddStrokes(0, listOf(4), global = true), ImportImage(0), SaveMath(0, listOf("m")))
        val generation = manifest().storageGeneration
        apply(CopyPage(0))
        assertEquals("copied without a rebuild", generation, manifest().storageGeneration)
        assertEquals(setOf(5, 6, 7, 8), state.strokesOn(state.pageAt(1)).toSet())
        apply(RemoveStrokes(listOf(1, 6, 4)))
        assertMatchesAfterRestart()
        apply(Compact)
        assertMatchesAfterRestart()
    }

    @Test
    fun aCopyCompactedRightAwayKeepsItsStrokes() {
        apply(AddStrokes(0, listOf(1, 2)), AddStrokes(0, listOf(3), global = true), CopyPage(0), Compact)
        assertMatchesAfterRestart()
    }
}
