// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.tools

import android.graphics.Color
import com.lavacrafter.notes.data.BrushKind
import com.lavacrafter.notes.data.BrushPresetSnapshot
import com.lavacrafter.notes.data.BrushSettingsSnapshot
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasBrushStateTest {
    @Test
    fun defaultsContainAllFiveFixedPresets() {
        val state = CanvasBrushState()

        assertEquals(
            listOf(BrushPresetId.DefaultPen1, BrushPresetId.DefaultPen2, BrushPresetId.DefaultPencil),
            state.penPresets.map { it.id },
        )
        assertEquals(
            listOf(BrushPresetId.DefaultHighlighter1, BrushPresetId.DefaultHighlighter2),
            state.highlighterPresets.map { it.id },
        )
        assertEquals(BrushKind.BALLPOINT_PEN, state.penPresets[1].kind)
        assertEquals(BrushKind.PENCIL, state.penPresets[2].kind)
    }

    @Test
    fun restorePreservesPen2AndPencilSelectionAndIndependentStates() {
        val state = CanvasBrushState()
        val snapshot = state.snapshot().copy(
            selectedPenPresetId = BrushPresetId.DefaultPen2.value,
            penPresets = listOf(
                preset(BrushPresetId.DefaultPen1, BrushKind.FOUNTAIN_PEN, Color.BLACK, 1f, 1f),
                preset(BrushPresetId.DefaultPen2, BrushKind.BALLPOINT_PEN, Color.BLUE, 2f, 1f),
                preset(BrushPresetId.DefaultPencil, BrushKind.PENCIL, Color.DKGRAY, 3f, 0.72f),
            ),
        )

        state.restore(snapshot)

        assertEquals(BrushPresetId.DefaultPen2, state.selectedPenPresetId)
        assertPreset(state.selectedPenPreset().snapshot(), Color.BLUE, 2f, 1f)
        assertPreset(state.presetState(BrushPresetId.DefaultPencil).snapshot(), Color.DKGRAY, 3f, 0.72f)

        state.selectedPenPresetId = BrushPresetId.DefaultPencil
        assertEquals(BrushPresetId.DefaultPencil, state.selectedPenPresetId)
        assertPreset(state.selectedPenPreset().snapshot(), Color.DKGRAY, 3f, 0.72f)
    }

    @Test
    fun restorePreservesHighlighter2SelectionAndIndependentStates() {
        val state = CanvasBrushState()
        val snapshot = state.snapshot().copy(
            selectedHighlighterPresetId = BrushPresetId.DefaultHighlighter2.value,
            highlighterPresets = listOf(
                preset(BrushPresetId.DefaultHighlighter1, BrushKind.HIGHLIGHTER, Color.YELLOW, 10f, 0.4f),
                preset(BrushPresetId.DefaultHighlighter2, BrushKind.HIGHLIGHTER, Color.CYAN, 20f, 0.6f),
            ),
        )

        state.restore(snapshot)

        assertEquals(BrushPresetId.DefaultHighlighter2, state.selectedHighlighterPresetId)
        assertPreset(state.selectedHighlighterPreset().snapshot(), Color.CYAN, 20f, 0.6f)
        assertPreset(state.presetState(BrushPresetId.DefaultHighlighter1).snapshot(), Color.YELLOW, 10f, 0.4f)
    }

    @Test
    fun restoreRejectsSelectedPresetFromTheWrongFamily() {
        val state = CanvasBrushState()
        val snapshot = state.snapshot().copy(
            selectedPenPresetId = BrushPresetId.DefaultHighlighter2.value,
            selectedHighlighterPresetId = BrushPresetId.DefaultPencil.value,
        )

        state.restore(snapshot)

        assertEquals(BrushPresetId.DefaultPen1, state.selectedPenPresetId)
        assertEquals(BrushPresetId.DefaultHighlighter1, state.selectedHighlighterPresetId)
    }

    @Test
    fun snapshotRestoreRoundTripPreservesAllFivePresets() {
        val state = CanvasBrushState()
        state.presetState(BrushPresetId.DefaultPen1).size = 0.5f
        state.presetState(BrushPresetId.DefaultPen2).size = 1f
        state.presetState(BrushPresetId.DefaultPencil).size = 2f
        state.presetState(BrushPresetId.DefaultHighlighter1).size = 8f
        state.presetState(BrushPresetId.DefaultHighlighter2).size = 12f
        state.selectedPenPresetId = BrushPresetId.DefaultPencil
        state.selectedHighlighterPresetId = BrushPresetId.DefaultHighlighter2

        val restored = CanvasBrushState().apply { restore(state.snapshot()) }

        assertEquals(3, restored.penPresets.size)
        assertEquals(2, restored.highlighterPresets.size)
        assertEquals(BrushPresetId.DefaultPencil, restored.selectedPenPresetId)
        assertEquals(BrushPresetId.DefaultHighlighter2, restored.selectedHighlighterPresetId)
        assertEquals(0.5f, restored.presetState(BrushPresetId.DefaultPen1).size, 0f)
        assertEquals(1f, restored.presetState(BrushPresetId.DefaultPen2).size, 0f)
        assertEquals(2f, restored.presetState(BrushPresetId.DefaultPencil).size, 0f)
        assertEquals(8f, restored.presetState(BrushPresetId.DefaultHighlighter1).size, 0f)
        assertEquals(12f, restored.presetState(BrushPresetId.DefaultHighlighter2).size, 0f)
    }

    @Test
    fun restoreMigratesAllFiveLegacyPresetSnapshots() {
        val state = CanvasBrushState()

        state.restore(
            BrushSettingsSnapshot(
                version = 1,
                selectedPenPresetId = "PENCIL",
                selectedHighlighterPresetId = "HIGHLIGHTER_2",
                pen1 = legacyPreset(Color.BLACK, 1f, 1f),
                pen2 = legacyPreset(Color.BLUE, 2f, 1f),
                pencil = legacyPreset(Color.DKGRAY, 3f, 0.72f),
                highlighter1 = legacyPreset(Color.YELLOW, 8f, 0.4f),
                highlighter2 = legacyPreset(Color.CYAN, 12f, 0.6f),
            ),
        )

        assertEquals(BrushPresetId.DefaultPencil, state.selectedPenPresetId)
        assertEquals(BrushPresetId.DefaultHighlighter2, state.selectedHighlighterPresetId)
        assertPreset(state.presetState(BrushPresetId.DefaultPen2).snapshot(), Color.BLUE, 2f, 1f)
        assertPreset(state.selectedPenPreset().snapshot(), Color.DKGRAY, 3f, 0.72f)
        assertPreset(state.selectedHighlighterPreset().snapshot(), Color.CYAN, 12f, 0.6f)
    }

    @Test
    fun pencilOpacityReachesTheActualBrush() {
        val state = CanvasBrushState()
        val pencil = state.presetState(BrushPresetId.DefaultPencil)

        val brush = brushFromPreset(pencil)

        assertEquals(0.72f, brush.alpha, 0f)
        assertEquals(184, Color.alpha(brush.color))
    }

    @Test
    fun newPenCopiesLastEditedPenRatherThanCurrentSelectionIncludingColorAndPressure() {
        val state = CanvasBrushState()
        val source = state.penPresets[2]
        source.color = androidx.compose.ui.graphics.Color.Red
        source.size = 3f
        source.pressureSettings = com.lavacrafter.notes.data.AdvancedPressureSettings(0.2f, 0.8f, 2f, 10f)
        state.markPenEdited(source.id)
        state.selectedPenPresetId = state.penPresets[0].id
        val added = state.addPenPreset()
        assertEquals(source.snapshot().copy(id = added.id.value, name = null), added.snapshot())
        added.color = androidx.compose.ui.graphics.Color.Blue
        added.pressureSettings = com.lavacrafter.notes.data.AdvancedPressureSettings()
        assertEquals(androidx.compose.ui.graphics.Color.Red, source.color)
        assertEquals(10f, source.pressureSettings.maxWidth, 0f)
    }

    @Test
    fun newPenFallsBackToDefaultsWhenNoLastEditedPenOrWhenItWasDeleted() {
        val state = CanvasBrushState()
        state.selectedPenPresetId = BrushPresetId.DefaultPencil
        val default = state.penPresets.first().snapshot()
        val first = state.addPenPreset()
        assertEquals(default.copy(id = first.id.value, name = null), first.snapshot())
        state.markPenEdited(BrushPresetId.DefaultPencil)
        state.deletePenPreset(BrushPresetId.DefaultPencil)
        val restored = CanvasBrushState().apply { restore(state.snapshot()) }
        assertEquals(state.penPresets.map { it.id }, restored.penPresets.map { it.id })
        val next = restored.addPenPreset()
        assertEquals(default.copy(id = next.id.value, name = null), next.snapshot())
    }

    @Test
    fun reorderingPreservesPenIdentitySettingsSelectionAndLastEditedSource() {
        val state = CanvasBrushState()
        val original = state.penPresets.map { it.snapshot() }
        val source = state.penPresets[0]
        source.pressureSettings = com.lavacrafter.notes.data.AdvancedPressureSettings(0.2f, 0.8f, 2f, 10f)
        state.markPenEdited(source.id)
        state.selectedPenPresetId = BrushPresetId.DefaultPencil
        state.movePenPreset(source.id, 2)
        state.movePenPreset(BrushPresetId.DefaultPencil, 0)
        val restored = CanvasBrushState().apply { restore(state.snapshot()) }
        assertEquals(listOf(BrushPresetId.DefaultPencil, BrushPresetId.DefaultPen2, BrushPresetId.DefaultPen1), restored.penPresets.map { it.id })
        assertEquals(BrushPresetId.DefaultPencil, restored.selectedPenPresetId)
        assertEquals(original[2], restored.penPresets[0].snapshot())
        assertEquals(original[1], restored.penPresets[1].snapshot())
        assertEquals(source.snapshot(), restored.penPresets[2].snapshot())
        val clone = restored.addPenPreset()
        assertEquals(source.snapshot().copy(id = clone.id.value, name = null), clone.snapshot())
    }

    @Test
    fun deletingPensPreservesSelectionOrChoosesNeighborAndKeepsTheLastPen() {
        val state = CanvasBrushState()
        assertEquals(true, state.deletePenPreset(BrushPresetId.DefaultPen2))
        assertEquals(BrushPresetId.DefaultPen1, state.selectedPenPresetId)
        assertEquals(true, state.deletePenPreset(BrushPresetId.DefaultPen1))
        assertEquals(BrushPresetId.DefaultPencil, state.selectedPenPresetId)
        assertEquals(false, state.deletePenPreset(BrushPresetId.DefaultPencil))
        val restored = CanvasBrushState().apply { restore(state.snapshot()) }
        assertEquals(listOf(BrushPresetId.DefaultPencil), restored.penPresets.map { it.id })
        assertEquals(BrushPresetId.DefaultPencil, restored.selectedPenPresetId)
    }

    @Test
    fun aNewHighlighterCopiesTheLastHighlighterEditedAndIsSelected() {
        val state = CanvasBrushState()
        val pens = state.penPresets.map { it.id }
        val edited = state.presetState(BrushPresetId.DefaultHighlighter2)
        edited.size = 18f
        edited.alpha = 0.3f
        state.markPenEdited(edited.id)
        // Editing a pen does not change which highlighter a new one copies.
        state.markPenEdited(BrushPresetId.DefaultPen1)

        val added = state.addPenPreset(BrushKind.HIGHLIGHTER)

        assertEquals(pens, state.penPresets.map { it.id })
        assertEquals(listOf(BrushPresetId.DefaultHighlighter1, BrushPresetId.DefaultHighlighter2, added.id),
            state.highlighterPresets.map { it.id })
        assertEquals(added.id, state.selectedHighlighterPresetId)
        assertEquals(BrushPresetId.DefaultPen1, state.selectedPenPresetId)
        assertEquals(edited.snapshot().copy(id = added.id.value), added.snapshot())
    }

    @Test
    fun withNoHighlighterEditedANewHighlighterCopiesTheFirstDefault() {
        val state = CanvasBrushState()
        val default = state.presetState(BrushPresetId.DefaultHighlighter1).snapshot()
        state.presetState(BrushPresetId.DefaultHighlighter1).size = 12f

        val added = state.addPenPreset(BrushKind.HIGHLIGHTER)

        assertEquals(default.copy(id = added.id.value), added.snapshot())
    }

    @Test
    fun highlightersAreDeletedAndMovedAmongHighlightersAndOneStays() {
        val state = CanvasBrushState()
        val third = state.addPenPreset(BrushKind.HIGHLIGHTER).id

        assertEquals(true, state.movePenPreset(third, 0))
        assertEquals(listOf(third, BrushPresetId.DefaultHighlighter1, BrushPresetId.DefaultHighlighter2),
            state.highlighterPresets.map { it.id })
        assertEquals(3, state.penPresets.size)

        assertEquals(true, state.deletePenPreset(third))
        assertEquals(BrushPresetId.DefaultHighlighter1, state.selectedHighlighterPresetId)
        assertEquals(BrushPresetId.DefaultPen1, state.selectedPenPresetId)
        assertEquals(true, state.deletePenPreset(BrushPresetId.DefaultHighlighter1))
        assertEquals(false, state.deletePenPreset(BrushPresetId.DefaultHighlighter2))
        assertEquals(listOf(BrushPresetId.DefaultHighlighter2), state.highlighterPresets.map { it.id })
        assertEquals(BrushPresetId.DefaultHighlighter2, state.selectedHighlighterPresetId)
        assertEquals(false, state.movePenPreset(BrushPresetId("missing"), 0))
    }

    @Test
    fun addedHighlightersAndTheLastOneEditedSurviveARestore() {
        val state = CanvasBrushState()
        val added = state.addPenPreset(BrushKind.HIGHLIGHTER)
        added.rename("重点")
        added.size = 22f
        state.markPenEdited(added.id)

        val restored = CanvasBrushState().apply { restore(state.snapshot()) }

        assertEquals(state.snapshot(), restored.snapshot())
        assertEquals(added.id, restored.selectedHighlighterPresetId)
        assertEquals(22f, restored.addPenPreset(BrushKind.HIGHLIGHTER).size, 0f)
    }

    private fun preset(
        id: BrushPresetId,
        kind: BrushKind,
        color: Int,
        size: Float,
        alpha: Float,
    ) = BrushPresetSnapshot(id = id.value, kind = kind, colorArgb = color, size = size, alpha = alpha)

    private fun legacyPreset(color: Int, size: Float, alpha: Float): BrushPresetSnapshot =
        BrushPresetSnapshot(colorArgb = color, size = size, alpha = alpha)

    private fun assertPreset(actual: BrushPresetSnapshot, color: Int, size: Float, alpha: Float) {
        assertEquals(color, actual.colorArgb)
        assertEquals(size, actual.size, 0f)
        assertEquals(alpha, actual.alpha, 0f)
    }

    @Test
    fun changingAPenKindReplacesItInPlaceAndKeepsItsSettings() {
        val state = CanvasBrushState()
        state.selectedPenPresetId = BrushPresetId.DefaultPen2
        state.markPenEdited(BrushPresetId.DefaultPen2)
        val before = state.penPresets[1]
        before.rename("批注")
        before.size = 40f

        val changed = checkNotNull(state.changePenKind(BrushPresetId.DefaultPen2, BrushKind.PENCIL))

        val after = state.penPresets[1]
        assertEquals(changed, after.id)
        assertEquals(BrushKind.PENCIL, after.kind)
        assertEquals("批注", after.name)
        assertEquals(before.color, after.color)
        assertEquals(before.pressureSettings, after.pressureSettings)
        assertEquals(clampBrushSize(BrushKind.PENCIL, 40f), after.size, 0f)
        assertEquals(changed, state.selectedPenPresetId)
        assertEquals(3, state.penPresets.size)
        // The pen is now a pencil, so a new pen copies it.
        assertEquals(BrushKind.PENCIL, state.addPenPreset().kind)
    }

    @Test
    fun changingToTheSameKindOrAnUnknownPenChangesNothing() {
        val state = CanvasBrushState()
        val ids = state.penPresets.map { it.id }
        assertEquals(BrushPresetId.DefaultPen1, state.changePenKind(BrushPresetId.DefaultPen1, BrushKind.FOUNTAIN_PEN))
        assertEquals(null, state.changePenKind(BrushPresetId("missing"), BrushKind.PENCIL))
        assertEquals(ids, state.penPresets.map { it.id })
    }
}
