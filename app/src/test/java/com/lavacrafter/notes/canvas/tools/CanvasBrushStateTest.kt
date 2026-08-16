package com.lavacrafter.notes.canvas.tools

import android.graphics.Color
import com.lavacrafter.notes.data.BrushKind
import com.lavacrafter.notes.data.BrushPresetSnapshot
import com.lavacrafter.notes.data.BrushSettingsSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasBrushStateTest {
    @Test
    fun defaultsContainExactlyTwoFountainPenPresets() {
        val state = CanvasBrushState()

        assertEquals(2, state.penPresets.size)
        assertTrue(state.penPresets.all { it.kind == BrushKind.FOUNTAIN_PEN })
        assertEquals("Fountain Pen 1", state.penPresets[0].name)
        assertEquals("Fountain Pen 2", state.penPresets[1].name)
    }

    @Test
    fun addPenPresetClonesCurrentPresetSelectsItAndUsesStableId() {
        val state = CanvasBrushState()
        state.selectedPenPreset().apply {
            color = androidx.compose.ui.graphics.Color.Red
            size = 9f
            alpha = 0.6f
        }

        val added = state.addPenPreset()

        assertEquals(3, state.penPresets.size)
        assertEquals(added.id, state.selectedPenPresetId)
        assertNotEquals(BrushPresetId.DefaultPen1, added.id)
        assertEquals(BrushKind.FOUNTAIN_PEN, added.kind)
        assertPreset(added.snapshot(), Color.RED, 9f, 0.6f)
    }

    @Test
    fun deleteSelectedPenPresetSelectsNextPresetAndNeverReachesZero() {
        val state = CanvasBrushState()
        state.selectedPenPresetId = BrushPresetId.DefaultPen1

        assertTrue(state.deletePenPreset())
        assertEquals(1, state.penPresets.size)
        assertEquals(BrushPresetId.DefaultPen2, state.selectedPenPresetId)
        assertFalse(state.deletePenPreset())
        assertEquals(1, state.penPresets.size)
    }

    @Test
    fun restoreMigratesV1PenAndHighlighterSelectionsToDynamicPresets() {
        val state = CanvasBrushState()
        val snapshot = BrushSettingsSnapshot(
            version = 1,
            selectedPenPresetId = "PEN_2",
            selectedHighlighterPresetId = "HIGHLIGHTER_2",
            pen1 = preset(Color.BLACK, 5f, 1f),
            pen2 = preset(Color.BLUE, 8f, 0.25f),
            pencil = preset(Color.DKGRAY, 7f, 0.35f),
            highlighter1 = preset(Color.YELLOW, 20f, 0.4f),
            highlighter2 = preset(Color.CYAN, 32f, 0.62f),
        )

        state.restore(snapshot)

        assertEquals(BrushPresetId.DefaultPen2, state.selectedPenPresetId)
        assertPreset(state.selectedPenPreset().snapshot(), Color.BLUE, 8f, 0.25f)
        assertPreset(state.penPresets[0].snapshot(), Color.BLACK, 5f, 1f)
        assertEquals(BrushPresetId.DefaultHighlighter2, state.selectedHighlighterPresetId)
        assertPreset(state.selectedHighlighterPreset().snapshot(), Color.CYAN, 32f, 0.62f)
        assertTrue(state.penPresets.all { it.kind == BrushKind.FOUNTAIN_PEN })
    }

    @Test
    fun restoreMigratesLegacyPencilSelectionToTheFirstFountainPen() {
        val state = CanvasBrushState()

        state.restore(
            BrushSettingsSnapshot(
                version = 1,
                selectedPenPresetId = "PENCIL",
                pen1 = preset(Color.MAGENTA, 6f, 1f),
                pencil = preset(Color.DKGRAY, 18f, 0.3f),
            ),
        )

        assertEquals(BrushPresetId.DefaultPen1, state.selectedPenPresetId)
        assertPreset(state.selectedPenPreset().snapshot(), Color.MAGENTA, 6f, 1f)
    }

    @Test
    fun v2SnapshotRoundTripPreservesUserPresetAndSelection() {
        val state = CanvasBrushState()
        val added = state.addPenPreset()
        added.size = 12f
        val snapshot = state.snapshot()
        val restored = CanvasBrushState()

        restored.restore(snapshot)

        assertEquals(2, snapshot.version)
        assertEquals(3, restored.penPresets.size)
        assertEquals(added.id, restored.selectedPenPresetId)
        assertEquals(12f, restored.selectedPenPreset().size, 0f)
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
