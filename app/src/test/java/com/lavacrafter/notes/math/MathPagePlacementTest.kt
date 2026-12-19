// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.RectF
import com.lavacrafter.notes.data.MathSnapshot
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.data.READABLE_MATH_SNAPSHOT_VERSIONS
import com.lavacrafter.notes.data.requiredMathWidgetFileVersion
import com.lavacrafter.notes.data.toMathWidget
import com.lavacrafter.notes.data.toSnapshot
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MathPagePlacementTest {
    private fun embedOnPage(bounds: RectF) = MathWidget(
        id = 1L,
        bounds = bounds,
        interactionMode = MathWidgetInteractionMode.EMBED,
        storageRole = MathWidgetStorageRole.EMBED,
        notePageId = 7L,
        pageIndex = notePageIndexToStoredMathPageIndex(0),
        pagePlacement = MathPagePlacement(0f, 0f, RectF(bounds)),
    )

    @Test
    fun aWidgetMovesWithItsPage() {
        val stored = embedOnPage(RectF(10f, 20f, 110f, 70f))

        val placed = stored.placedAt(164.5f, 1141f)
        assertEquals(RectF(174.5f, 1161f, 274.5f, 1211f), placed.bounds)
        assertSame("placing again at the same origin changes nothing", placed, placed.placedAt(164.5f, 1141f))

        // The page moved (re-centered on a wider document, pages inserted before it).
        val moved = placed.placedAt(0f, 2300f)
        assertEquals(RectF(10f, 2320f, 110f, 2370f), moved.bounds)
        assertEquals(RectF(10f, 20f, 110f, 70f), moved.boundsOnPageOrNull())
    }

    @Test
    fun unchangedBoundsGiveBackTheStoredNumbersExactly() {
        // Offsetting there and back would not return 0.1 exactly.
        val stored = embedOnPage(RectF(0.1f, 0.3f, 0.7f, 0.9f))
        val placed = stored.placedAt(397.37f, 12345.678f).placedAt(13.3f, 999.9f)
        assertEquals(RectF(0.1f, 0.3f, 0.7f, 0.9f), placed.boundsOnPageOrNull())
    }

    @Test
    fun editedBoundsAreSavedRelativeToThePage() {
        val placed = embedOnPage(RectF(10f, 20f, 110f, 70f)).placedAt(100f, 1000f)
        val dragged = placed.copy(bounds = RectF(150f, 1050f, 250f, 1100f))
        assertEquals(RectF(50f, 50f, 150f, 100f), dragged.boundsOnPageOrNull())
        assertEquals(RectF(50f, 50f, 150f, 100f), dragged.toSnapshot().toMathWidget().bounds)
    }

    @Test
    fun aWidgetNotTiedToAPageKeepsItsDocumentBoundsWhenPlaced() {
        val documentBounds = RectF(500f, 1500f, 600f, 1600f)
        val untied = embedOnPage(documentBounds).copy(pagePlacement = null)
        assertNull(untied.boundsOnPageOrNull())

        val placed = untied.placedAt(100f, 1141f)
        assertEquals(documentBounds, placed.bounds)
        assertEquals(RectF(400f, 359f, 500f, 459f), placed.boundsOnPageOrNull())
    }

    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun boundsOnThePageAreSavedAsVersion13AndOlderMathAsBefore() {
        val placed = embedOnPage(RectF(10f, 20f, 110f, 70f)).placedAt(100f, 1000f)
        val saved = placed.toSnapshot()
        assertTrue(saved.boundsOnPage)
        assertEquals(10f, saved.bounds.left)
        assertEquals(20f, saved.bounds.top)
        assertEquals(13, requiredMathWidgetFileVersion(listOf(saved)))
        assertTrue(13 in READABLE_MATH_SNAPSHOT_VERSIONS)

        val bytes = ProtoBuf.encodeToByteArray(MathSnapshot.serializer(), MathSnapshot(version = 13, widgets = listOf(saved)))
        val read = ProtoBuf.decodeFromByteArray(MathSnapshot.serializer(), bytes).widgets.single().toMathWidget()
        assertEquals(RectF(10f, 20f, 110f, 70f), read.bounds)
        assertEquals(MathPagePlacement(0f, 0f, RectF(10f, 20f, 110f, 70f)), read.pagePlacement)

        // Math not tied to a page (workspace math, or document bounds of an older version) is written as before.
        val untied = placed.copy(pagePlacement = null).toSnapshot()
        assertFalse(untied.boundsOnPage)
        assertEquals(110f, untied.bounds.left)
        assertEquals(7, requiredMathWidgetFileVersion(listOf(untied)))
        assertNull(untied.toMathWidget().pagePlacement)
    }

    /**
     * Math in document coordinates is tied to its page in the canvas layout: page 1 centered on the
     * wider page 2, an 18 px gap. Math already tied to a page moves with it; math whose page is gone stays as it is.
     */
    @Test
    fun mathIsPlacedOnItsPageInTheCanvasLayout() {
        val pages = listOf(
            PageContentData(pageId = 7L, pageIndex = 0, pageSize = PageSizeData(794f, 1123f)),
            PageContentData(pageId = 8L, pageIndex = 1, pageSize = PageSizeData(1123f, 794f)),
        )
        val tied = embedOnPage(RectF(10f, 20f, 110f, 70f))
        val shift = (1123f - 794f) / 2f
        val older = tied.copy(id = 2L, bounds = RectF(shift + 10f, 20f, shift + 110f, 70f), pagePlacement = null)
        val onSecond = older.copy(id = 3L, notePageId = 8L, pageIndex = notePageIndexToStoredMathPageIndex(1),
            bounds = RectF(10f, 1123f + 18f + 5f, 110f, 1123f + 18f + 55f))
        val pageGone = older.copy(id = 4L, notePageId = 99L)

        val origins = pageOriginsOf(pages, 18f)
        assertNull("its page is gone", pageGone.placedOnPageOrNull(pages, origins))
        val placed = listOf(tied, older, onSecond, pageGone).map { it.placedOnPageOrNull(pages, origins) ?: it }

        assertEquals(RectF(10f, 20f, 110f, 70f), placed[0].boundsOnPageOrNull())
        assertEquals(RectF(shift + 10f, 20f, shift + 110f, 70f), placed[0].bounds)
        assertEquals(RectF(10f, 20f, 110f, 70f), placed[1].boundsOnPageOrNull())
        assertEquals(older.bounds, placed[1].bounds)
        assertEquals(RectF(10f, 5f, 110f, 55f), placed[2].boundsOnPageOrNull())
        assertSame(pageGone, placed[3])
    }
}
