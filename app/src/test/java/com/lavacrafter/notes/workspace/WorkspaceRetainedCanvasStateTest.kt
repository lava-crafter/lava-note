package com.lavacrafter.notes.workspace

import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.math.MathEditorDraft
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.math.MathEditorRequest
import com.lavacrafter.notes.math.MathMeasurementDisplayMode
import com.lavacrafter.notes.math.MathPointSettingsDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceRetainedCanvasStateTest {
    @Test
    fun `hiding math float keeps draft input and preview state`() {
        val state = MathPaneDraftState()
        val request = MathEditorRequest(
            operation = MathEditorOperation.FUNCTION,
            center = Offset.Zero,
            dependencyGroupId = 1L,
            expression = "x^2 + 1",
        )
        val editorDraft = MathEditorDraft.fromRequest(request).copy(
            pointX = "not-a-number",
            expression = "x + ???",
        )
        val settingsDraft = MathPointSettingsDraft(
            xText = "still-editing",
            yText = "2",
            displayMode = MathMeasurementDisplayMode.OFF,
        )
        state.editorDraft = editorDraft
        state.editorRequest = editorDraft.request
        state.editorDraftKey = "operation:FUNCTION"
        state.editorDrafts[state.editorDraftKey!!] = editorDraft
        state.editorVisible = true
        state.pointSettingsWidgetId = 7L
        state.pointSettingsDrafts[7L] = settingsDraft
        state.pointSettingsDraft = settingsDraft
        state.pointSettingsVisible = true
        state.embedSelectionStartMathPoint = Offset(1f, 2f)
        state.embedSelectionCurrentMathPoint = Offset(3f, 4f)
        state.embedSelectionModeEnabled = true

        state.hideFloatingUi()

        assertFalse(state.editorVisible)
        assertFalse(state.pointSettingsVisible)
        assertFalse(state.embedSelectionModeEnabled)
        state.editorDraft = state.editorDrafts[state.editorDraftKey!!]
        state.pointSettingsDraft = state.pointSettingsDrafts[state.pointSettingsWidgetId!!]
        state.editorVisible = true
        state.pointSettingsVisible = true
        assertTrue(state.editorVisible)
        assertTrue(state.pointSettingsVisible)
        assertEquals(editorDraft, state.editorDraft)
        assertEquals(settingsDraft, state.pointSettingsDraft)
        assertEquals(editorDraft.request, state.editorRequest)
        assertEquals(Offset(1f, 2f), state.embedSelectionStartMathPoint)
        assertEquals(Offset(3f, 4f), state.embedSelectionCurrentMathPoint)
    }

    @Test
    fun `math drafts are retained per page in a tab`() {
        val state = WorkspaceRetainedPaneState()

        assertSame(state.mathDraft(10L, 20L, 30L), state.mathDraft(10L, 20L, 30L))
        assertNotSame(state.mathDraft(10L, 20L, 30L), state.mathDraft(10L, 20L, 31L))
    }
}
