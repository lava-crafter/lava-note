// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import android.graphics.RectF
import com.lavacrafter.notes.math.boundsOnPageOrNull
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Math an older version saved in document coordinates is placed on its page for the whole branch when the
 * note opens, not only on the pages the canvas has loaded: a page loaded after the layout changed would
 * otherwise be tied to the wrong place.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class OlderMathPlacementTest {
    private lateinit var lab: StorageLab

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        lab.initializeNote()
        lab.activatePageStore()
    }

    @After
    fun tearDown() {
        lab.close()
    }

    @Test
    fun olderMathOnEveryPageIsWrittenAgainRelativeToItsPage() = runBlocking {
        val repository = lab.newRepository()
        repository.addStandardPage(lab.noteId, lab.branchId, null)
        val pages = repository.loadPageContents(lab.noteId, lab.branchId)
        val second = pages[1]
        val gap = 18f
        val secondTop = pages[0].pageSize.height + gap
        // As an older version saved it: document coordinates, nothing tying it to the page.
        val older = StorageLab.mathWidget(1L, "a", second.pageId, 1)
            .copy(bounds = RectF(10f, secondTop + 20f, 110f, secondTop + 70f))
        repository.saveMathWidgetsForPages(lab.noteId, lab.branchId, setOf(second.pageId), listOf(older))
        assertNull(repository.loadMathWidgets(lab.noteId, lab.branchId).single().pagePlacement)

        assertTrue(repository.placeMathOnPages(lab.noteId, lab.branchId, gap))

        val placed = repository.loadMathWidgets(lab.noteId, lab.branchId).single()
        assertEquals(RectF(10f, 20f, 110f, 70f), placed.boundsOnPageOrNull())
        // What the canvas reads when it loads the page.
        assertEquals(
            RectF(10f, 20f, 110f, 70f),
            repository.loadPage(lab.noteId, lab.branchId, 1).mathWidgets.single().boundsOnPageOrNull(),
        )
        assertFalse("placed once", repository.placeMathOnPages(lab.noteId, lab.branchId, gap))
    }
}
