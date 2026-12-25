// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.paper

import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.PageBackgroundData
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasFormat
import com.lavacrafter.notes.model.CanvasOrientation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PaperPickerStateTest {
    private val a4 = NotePageDefaults(PageSizeData(794f, 1123f), PageBackgroundData(kind = PageBackgroundKind.LINED))

    @Test
    fun nothingTouchedChangesNothing() {
        val own = NotePageDefaults(PageSizeData(812.5f, 1000.25f), PageBackgroundData(PageBackgroundKind.GRID, "t", mapOf("spacingPx" to "48")))
        assertEquals(a4, PaperPickerState(a4).paper)
        assertEquals(own, PaperPickerState(own).paper)
        assertTrue("a size of one's own is shown", PaperPickerState(own).advanced)
    }

    @Test
    fun theOrientationStaysWithAnotherFormatAndTurnsOnesOwnSize() {
        val state = PaperPickerState(a4)
        state.chooseOrientation(CanvasOrientation.LANDSCAPE)
        state.chooseFormat(CanvasFormat.US_LEGAL)
        assertEquals(PageSizeData(1344f, 816f), state.paper?.defaultPageSize)
        assertEquals(CanvasConfig(CanvasFormat.US_LEGAL, CanvasOrientation.LANDSCAPE), state.config)

        state.chooseOwnSize()
        assertEquals("it starts from the last one", PageSizeData(1344f, 816f), state.paper?.defaultPageSize)
        state.chooseOrientation(CanvasOrientation.PORTRAIT)
        assertEquals(PageSizeData(816f, 1344f), state.paper?.defaultPageSize)
        state.chooseOrientation(CanvasOrientation.PORTRAIT)
        assertEquals(PageSizeData(816f, 1344f), state.paper?.defaultPageSize)
    }

    @Test
    fun aSizeThatIsNoSizeGivesNoPaper() {
        val state = PaperPickerState(a4)
        state.chooseOwnSize()
        listOf("", "abc", "0", "-5", "NaN", "Infinity", "50", "7942000").forEach { text ->
            state.widthText = text
            assertNull(text, state.paper)
        }
        state.widthText = " 600 "
        assertEquals(PageSizeData(600f, 1123f), state.paper?.defaultPageSize)
    }

    @Test
    fun aSizeFromBeforeThereWereLimitsStaysUntilItIsChanged() {
        val large = NotePageDefaults(PageSizeData(9000f, 1123f), PageBackgroundData(kind = PageBackgroundKind.BLANK))
        val state = PaperPickerState(large)
        assertEquals(large, state.paper)
        state.widthText = "9001"
        assertNull(state.paper)
    }

    @Test
    fun anInfiniteCanvasIsTheOneOfTheSettingsAlsoAfterALandscapePage() {
        val infinite = CanvasConfig(CanvasFormat.INFINITE)
        val state = PaperPickerState(a4, infinite)
        state.chooseFormat(CanvasFormat.A4)
        state.chooseOrientation(CanvasOrientation.LANDSCAPE)
        state.chooseFormat(CanvasFormat.INFINITE)
        assertEquals(infinite, state.config)
        assertEquals(a4, state.paper)
    }

    @Test
    fun theSpacingIsStoredOnlyOnceItIsChosen() {
        val state = PaperPickerState(a4)
        state.kind = PageBackgroundKind.DOT
        assertEquals(emptyMap<String, String>(), state.paper?.defaultBackground?.params)
        state.spacingPx = 23f
        assertEquals(mapOf("spacingPx" to "23.0"), state.paper?.defaultBackground?.params)
    }
}
