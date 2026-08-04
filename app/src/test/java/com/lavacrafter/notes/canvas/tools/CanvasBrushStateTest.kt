package com.lavacrafter.notes.canvas.tools

import android.graphics.Color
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
    fun restoreMigratesSelectedPen2SettingsIntoTheVisiblePressurePen() {
        val state = CanvasBrushState()
        val snapshot = settings(
            selectedPenPresetId = BrushPresetId.PEN_2.name,
            pen1 = preset(Color.BLACK, 5f, 1f),
            pen2 = preset(Color.BLUE, 8f, 0.25f),
        )

        state.restore(snapshot)

        assertEquals(BrushPresetId.PEN_1, state.selectedPenPresetId)
        assertPreset(state.penPreset1.snapshot(), Color.BLUE, 8f, 0.25f)
        assertPreset(state.penPreset2.snapshot(), Color.BLUE, 8f, 0.25f)
        assertEquals(BrushPresetId.PEN_1.name, state.snapshot().selectedPenPresetId)
    }

    @Test
    fun restoreMigratesSelectedPencilColorAndSizeButNormalizesOpacity() {
        val state = CanvasBrushState()
        val snapshot = settings(
            selectedPenPresetId = BrushPresetId.PENCIL.name,
            pencil = preset(Color.DKGRAY, 7f, 0.35f),
        )

        state.restore(snapshot)

        assertEquals(BrushPresetId.PEN_1, state.selectedPenPresetId)
        assertPreset(state.penPreset1.snapshot(), Color.DKGRAY, 7f, 1f)
        assertPreset(state.pencilPreset.snapshot(), Color.DKGRAY, 7f, 0.35f)
    }

    @Test
    fun restoreMigratesSelectedHighlighter2IncludingOpacity() {
        val state = CanvasBrushState()
        val snapshot = settings(
            selectedHighlighterPresetId = BrushPresetId.HIGHLIGHTER_2.name,
            highlighter1 = preset(Color.YELLOW, 20f, 0.4f),
            highlighter2 = preset(Color.CYAN, 32f, 0.62f),
        )

        state.restore(snapshot)

        assertEquals(BrushPresetId.HIGHLIGHTER_1, state.selectedHighlighterPresetId)
        assertPreset(state.highlighterPreset1.snapshot(), Color.CYAN, 32f, 0.62f)
        assertPreset(state.highlighterPreset2.snapshot(), Color.CYAN, 32f, 0.62f)
        assertEquals(BrushPresetId.HIGHLIGHTER_1.name, state.snapshot().selectedHighlighterPresetId)
    }

    private fun settings(
        selectedPenPresetId: String = BrushPresetId.PEN_1.name,
        selectedHighlighterPresetId: String = BrushPresetId.HIGHLIGHTER_1.name,
        pen1: BrushPresetSnapshot = preset(Color.BLACK, 5f, 1f),
        pen2: BrushPresetSnapshot = preset(Color.BLUE, 6f, 1f),
        pencil: BrushPresetSnapshot = preset(Color.DKGRAY, 4f, 0.7f),
        highlighter1: BrushPresetSnapshot = preset(Color.YELLOW, 20f, 0.4f),
        highlighter2: BrushPresetSnapshot = preset(Color.CYAN, 30f, 0.5f),
    ): BrushSettingsSnapshot {
        return BrushSettingsSnapshot(
            selectedPenPresetId = selectedPenPresetId,
            selectedHighlighterPresetId = selectedHighlighterPresetId,
            pen1 = pen1,
            pen2 = pen2,
            pencil = pencil,
            highlighter1 = highlighter1,
            highlighter2 = highlighter2,
        )
    }

    private fun preset(color: Int, size: Float, alpha: Float): BrushPresetSnapshot {
        return BrushPresetSnapshot(colorArgb = color, size = size, alpha = alpha)
    }

    private fun assertPreset(actual: BrushPresetSnapshot, color: Int, size: Float, alpha: Float) {
        assertEquals(color, actual.colorArgb)
        assertEquals(size, actual.size, 0f)
        assertEquals(alpha, actual.alpha, 0f)
    }
}
