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
}
