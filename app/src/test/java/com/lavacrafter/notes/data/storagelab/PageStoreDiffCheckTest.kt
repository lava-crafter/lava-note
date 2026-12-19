// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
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
 * The repair comparison is what the page store's writes are judged by, so it must itself see when
 * the manifest and the shards disagree, or when something is damaged. Each case breaks the page
 * store behind the repository's back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class PageStoreDiffCheckTest {
    private lateinit var lab: StorageLab
    private lateinit var state: ModelState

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
            // Folds the strokes into the shard snapshots, so the manifest alone carries the index.
            repository.compact(lab.noteId, lab.branchId, emptyList())
        }
    }

    @After
    fun tearDown() {
        lab.close()
    }

    private fun differences(): List<String> = lab.pageStoreDifferencesFromRepair()

    private fun assertReported(what: String) {
        val found = differences()
        assertTrue("expected a '$what' difference, found $found", found.any { what in it })
    }

    @Test
    fun aNoteWrittenThroughTheRepositoryMatches() {
        assertEquals(emptyList<String>(), differences())
    }

    @Test
    fun anIndexEntryOnTheWrongPageIsReported() {
        lab.rewriteManifest { it.copy(strokePageIndex = it.strokePageIndex + (1 to state.pageAt(1))) }
        assertReported("strokePageIndex")
    }

    @Test
    fun anIndexEntryForAStrokeNoShardHasIsReported() {
        lab.rewriteManifest { it.copy(strokePageIndex = it.strokePageIndex + (50 to state.pageAt(0))) }
        assertReported("strokePageIndex")
    }

    @Test
    fun aDamagedShardIsReported() {
        File(lab.pageDir(state.pageAt(1)), "strokes.snapshot").writeBytes(byteArrayOf(1, 2, 3))
        assertReported("repair losses")
    }

    @Test
    fun aPendingMarkerLeftBehindIsReported() {
        lab.fileStore.branchPageLegacySyncFile(lab.noteId, lab.branchId).apply { parentFile?.mkdirs() }.writeBytes(byteArrayOf(1))
        assertReported("pending-sync marker")
    }
}
