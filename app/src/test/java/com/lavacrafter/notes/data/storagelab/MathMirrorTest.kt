// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import android.graphics.RectF
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetInteractionMode
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * D5: math mirrors write only the pages whose math changed, per branch, and what they write is
 * what a rebuild from the legacy files would write.
 *
 * The note has four pages in two branches. Pages 1 and 2 embed a math workspace page, pages 0 and
 * 3 have plain math, every page has ink.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MathMirrorTest {
    private lateinit var lab: StorageLab
    private lateinit var repository: NoteContentRepository
    private lateinit var state: ModelState
    private lateinit var branches: List<String>
    private var workspaceId = 0L
    private var workspacePageId = 0L

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        lab.initializeNote()
        lab.activatePageStore()
        repository = lab.newRepository()
        state = ModelState(lab.observe().pages, emptyMap())
        runBlocking {
            listOf(AddPage(null), AddPage(null), AddPage(null), AddStrokes(0, listOf(1)), AddStrokes(1, listOf(2)),
                AddStrokes(2, listOf(3)), AddStrokes(3, listOf(4)), SaveMath(0, listOf("a")), SaveMath(3, listOf("d")))
                .forEach { op -> state = op.expected(state, op.run(repository, lab, state)) }
            val workspace = repository.createMathWorkspace(lab.noteId, "Geometry")
            workspaceId = workspace.workspaceId
            workspacePageId = repository.loadMathWorkspacePages(lab.noteId, workspaceId).single().workspacePageId
            repository.saveMathWorkspaceWidgets(
                lab.noteId, workspaceId, workspacePageId,
                listOf(MathWidget(id = 500L, geoObjects = listOf(GeoObject.Point(1.0, 2.0)), storageRole = MathWidgetStorageRole.WORKSPACE)),
            )
            val embeds = listOf(1, 2).map { index ->
                MathWidget(
                    id = 600L + index,
                    bounds = RectF(10f, 10f, 100f, 100f),
                    label = "embed$index",
                    notePageId = state.pageAt(index),
                    pageIndex = notePageIndexToStoredMathPageIndex(index),
                    workspaceId = workspaceId,
                    workspacePageId = workspacePageId,
                    storageRole = MathWidgetStorageRole.EMBED,
                    interactionMode = MathWidgetInteractionMode.EMBED,
                )
            }
            repository.saveMathWidgetsForPages(lab.noteId, lab.branchId, setOf(state.pageAt(1), state.pageAt(2)), embeds)
            val copy = repository.duplicateNoteBranch(lab.noteId, lab.branchId, "Copy")
            branches = listOf(lab.branchId, copy.branchId)
            // Opening the copy publishes its page store.
            lab.newRepository().openDocumentSession(lab.noteId, copy.branchId).also { session ->
                try { session.manifest(refresh = true) } finally { session.close() }
            }
        }
        lab.assertPageStoreMatchesLegacy("setup")
    }

    @After
    fun tearDown() {
        lab.close()
    }

    /** branch -> page -> shard files written there. */
    private fun shardFiles(stats: WriteStats): Map<String, Map<Long, Set<String>>> =
        stats.files.mapNotNull { Regex("^/branches/([^/]+)/pages/(\\d+)/[^/]+/([^/]+)$").find(it)?.destructured }
            .groupBy({ it.component1() }) { it.component2().toLong() to it.component3() }
            .mapValues { (_, files) -> files.groupBy({ it.first }) { it.second }.mapValues { it.value.toSet() } }

    private fun manifestWrites(stats: WriteStats): Set<String> =
        stats.files.mapNotNullTo(sortedSetOf()) { Regex("^/branches/([^/]+)/manifest\\.bin$").find(it)?.groupValues?.get(1) }

    private fun pagesOf(branch: String): List<Long> = runBlocking { repository.loadPageContents(lab.noteId, branch) }.map { it.pageId }

    private fun assertOnlyEmbedPagesRewritten(stats: WriteStats) {
        val written = shardFiles(stats)
        branches.forEach { branch ->
            val pages = pagesOf(branch)
            assertEquals("branch $branch", mapOf(pages[1] to setOf("math.bin"), pages[2] to setOf("math.bin")), written[branch])
        }
        assertEquals(branches.toSortedSet(), manifestWrites(stats))
    }

    @Test
    fun deletingAReferencedWorkspaceRewritesOnlyTheEmbeddingPagesOfEachBranch() {
        val (result, stats) = lab.recording { runBlocking { repository.deleteMathWorkspace(lab.noteId, workspaceId, confirmReferencedEmbeds = true) } }
        assertTrue(result.deleted)
        assertOnlyEmbedPagesRewritten(stats)
        lab.assertPageStoreMatchesLegacy("delete workspace")
    }

    @Test
    fun deletingAReferencedWorkspacePageRewritesOnlyTheEmbeddingPagesOfEachBranch() {
        val (result, stats) = lab.recording {
            runBlocking { repository.deleteMathWorkspacePage(lab.noteId, workspaceId, workspacePageId, confirmReferencedEmbeds = true) }
        }
        assertTrue(result.deleted)
        assertOnlyEmbedPagesRewritten(stats)
        lab.assertPageStoreMatchesLegacy("delete workspace page")
    }

    @Test
    fun aDeleteThatNeedsConfirmationWritesNothingToThePageStore() {
        val (result, stats) = lab.recording { runBlocking { repository.deleteMathWorkspace(lab.noteId, workspaceId, confirmReferencedEmbeds = false) } }
        assertTrue(result.requiresConfirmation)
        assertEquals(emptyMap<String, Any>(), shardFiles(stats))
        assertEquals(emptySet<String>(), manifestWrites(stats))
    }

    @Test
    fun aFullSaveOfUnchangedMathWritesNothingToThePageStore() {
        val (_, stats) = lab.recording {
            runBlocking {
                repository.saveMathWidgets(lab.noteId, lab.branchId, repository.loadMathWidgets(lab.noteId, lab.branchId))
            }
        }
        assertEquals(emptyMap<String, Any>(), shardFiles(stats))
        assertEquals(emptySet<String>(), manifestWrites(stats))
        lab.assertPageStoreMatchesLegacy("unchanged full save")
    }

    @Test
    fun aMultiPageSaveWritesOnlyThePagesThatChanged() {
        val pages = setOf(state.pageAt(0), state.pageAt(3))
        val (_, stats) = lab.recording {
            runBlocking {
                val current = repository.loadMathWidgets(lab.noteId, lab.branchId).filter { it.notePageId in pages }
                // Page 0 keeps its widget, page 3 gets a second one.
                repository.saveMathWidgetsForPages(lab.noteId, lab.branchId, pages, current + StorageLab.mathWidget(700L, "e", state.pageAt(3), 3))
            }
        }
        assertEquals(mapOf(lab.branchId to mapOf(state.pageAt(3) to setOf("math.bin"))), shardFiles(stats))
        assertEquals(setOf(lab.branchId), manifestWrites(stats))
        lab.assertPageStoreMatchesLegacy("multi-page save")
    }
}
