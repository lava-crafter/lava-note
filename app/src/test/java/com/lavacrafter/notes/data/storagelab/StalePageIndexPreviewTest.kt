// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import android.graphics.RectF
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.resolveMathEmbedWidgets
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.resolveRenderableMathWidgetsForPage
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Inserting or moving a page no longer rewrites the legacy strokes and math (5b-2), so their stored
 * page index goes stale. The preview is painted from the legacy content: what it selects for a page
 * must go by page id.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class StalePageIndexPreviewTest {
    private lateinit var lab: StorageLab
    private lateinit var state: ModelState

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

    @Test
    fun aBlankPageInsertedFirstDoesNotShowTheOldFirstPagesInkOrMath() {
        val repository = lab.newRepository()
        runBlocking {
            listOf(AddStrokes(0, listOf(1)), SaveMath(0, listOf("a")), AddPage(0))
                .forEach { op -> state = op.expected(state, op.run(repository, lab, state)) }
        }
        val inserted = state.pageAt(0)
        val old = state.pageAt(1)
        // The single-page save keeps the other pages' math as stored.
        runBlocking { repository.saveMathWidgets(lab.noteId, lab.branchId, 0, listOf(StorageLab.mathWidget(9_001, "b", inserted, 0))) }

        // What the preview is painted from: every page's strokes and math as stored, indexes as written.
        val store = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf)
        val manifest = store.readManifest(lab.noteId, lab.branchId)
        val storedStrokes = manifest.pages.flatMap { store.readPageStrokeData(lab.noteId, lab.branchId, manifest, it.pageId) }
        val storedMath = resolveMathEmbedWidgets(manifest.pages.flatMap { store.readPageMathWidgets(lab.noteId, lab.branchId, manifest, it.pageId) })

        val drawing = DrawingData().apply { strokes.addAll(storedStrokes.map { StorageLab.stroke(it.id, it.pageId, it.pageIndex) }) }
        val pageRect = RectF(0f, 0f, 1000f, 1000f)
        fun math(pageId: Long, pageIndex: Int) =
            resolveRenderableMathWidgetsForPage(
                storedMath, pageId, pageIndex, pageRect,
                PageLayout.build(emptyList(), 1f, 1f, pageGapPx = 0f, minimumPageCount = 0),
            ).map(StorageLab::mathLabel)

        assertEquals(emptyList<Int>(), drawing.strokesInPage(inserted, 0).map { it.id })
        assertEquals(listOf("b"), math(inserted, 0))
        assertEquals(listOf(1), drawing.strokesInPage(old, 1).map { it.id })
        assertEquals(listOf("a"), math(old, 1))
    }
}
