// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.OpType
import com.lavacrafter.notes.manager.StrokeManager
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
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
 * The rebuild comparison is what PR5's incremental mirrors are judged by, so it must itself see
 * every kind of divergence. Each case changes the page store behind the legacy files' back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class PageStoreDiffCheckTest {
    private lateinit var lab: StorageLab
    private lateinit var state: ModelState
    private lateinit var pageStore: BranchPageStore

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        lab.initializeNote()
        lab.activatePageStore()
        val repository = lab.newRepository()
        state = ModelState(lab.observe().pages, emptyMap())
        runBlocking {
            listOf(AddPage(null), AddStrokes(0, listOf(1, 2)), AddStrokes(1, listOf(3)), ImportImage(1), SaveMath(0, listOf("a")))
                .forEach { op -> state = op.expected(state, op.run(repository, lab, state)) }
        }
        pageStore = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf)
    }

    @After
    fun tearDown() {
        lab.close()
    }

    private fun differences(): List<String> = lab.pageStoreDifferencesFromRebuild()

    private fun assertReported(what: String) {
        val found = differences()
        assertTrue("expected a '$what' difference, found $found", found.any { what in it })
    }

    @Test
    fun aNoteWrittenThroughTheRepositoryMatches() {
        assertEquals(emptyList<String>(), differences())
    }

    @Test
    fun aStrokeOnlyThePageStoreHasIsReported() {
        pageStore.appendMutations(
            lab.noteId, lab.branchId,
            listOf(BranchNoteMutation(lab.branchId, OpType.ADD, StorageLab.stroke(50, state.pageAt(1), 1))),
        )
        assertReported("strokes of page ${state.pageAt(1)}")
        assertReported("strokePageIndex")
    }

    @Test
    fun anImageOnlyThePageStoreLacksIsReported() {
        pageStore.replaceImagePages(lab.noteId, lab.branchId, setOf(state.pageAt(1)), emptyList<ImageObjectData>())
        assertReported("images of page ${state.pageAt(1)}")
    }

    @Test
    fun mathOnlyThePageStoreHasIsReported() {
        val page = state.pageAt(1)
        pageStore.replaceMathPage(lab.noteId, lab.branchId, 1, listOf(StorageLab.mathWidget(9_999, "stray", page, 1)))
        assertReported("math of page $page")
    }

    @Test
    fun aPageListInAnotherOrderIsReported() {
        val manifest = pageStore.readManifest(lab.noteId, lab.branchId)
        val swapped = manifest.pages.reversed().mapIndexed { index, page -> page.copy(pageIndex = index) }
        pageStore.replaceFromLegacy(lab.noteId, lab.branchId, swapped, emptyList(), emptyList(), emptyList(), 0)
        assertReported("pages")
    }

    @Test
    fun aPendingMarkerLeftBehindIsReported() {
        lab.fileStore.branchPageLegacySyncFile(lab.noteId, lab.branchId).apply { parentFile?.mkdirs() }.writeBytes(byteArrayOf(1))
        assertReported("pending-sync marker")
    }
}
