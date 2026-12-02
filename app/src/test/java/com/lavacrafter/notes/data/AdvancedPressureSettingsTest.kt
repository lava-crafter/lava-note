// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import com.lavacrafter.notes.canvas.tools.CanvasBrushController
import com.lavacrafter.notes.canvas.tools.CanvasBrushState
import com.lavacrafter.notes.model.PressureResponse
import com.lavacrafter.notes.model.ToolType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalSerializationApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AdvancedPressureSettingsTest {
    @Test
    fun pressureEndpointsMidpointAndDeadZonesScaleProportionally() {
        val settings = AdvancedPressureSettings(0.2f, 0.8f, 2f, 10f)
        val expected = listOf(6f, 6f, 18f, 30f, 30f)
        listOf(0.1f, 0.2f, 0.5f, 0.8f, 0.9f).forEachIndexed { index, pressure ->
            assertEquals(expected[index], 3f * settings.maxWidth * settings.response.widthMultiplier(pressure), 0.00001f)
        }
    }

    @Test
    fun defaultsPreserveExistingWidthsAtEveryNotebookScale() {
        val settings = AdvancedPressureSettings()
        for (scale in listOf(0.25f, 1f, 5f, 16f)) {
            for (pressure in listOf(0f, 0.5f, 1f)) {
                assertEquals(scale * (0.68f + pressure * 0.32f), scale * settings.maxWidth * settings.response.widthMultiplier(pressure), 0.00001f)
            }
        }
    }

    @Test
    fun equalWidthsAndMissingPressureUseFixedMaximum() {
        val settings = AdvancedPressureSettings(0.2f, 0.8f, 2f, 2f)
        for (pressure in listOf(-1f, 0f, 0.5f, 1f)) {
            assertEquals(1f, settings.response.widthMultiplier(pressure), 0f)
        }
        assertEquals(1f, PressureResponse().widthMultiplier(-1f), 0f)
    }

    @Test
    fun invalidPressureAndWidthRangesAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { AdvancedPressureSettings(0.5f, 0.5f) }
        assertThrows(IllegalArgumentException::class.java) { AdvancedPressureSettings(Float.NaN, 1f) }
        assertThrows(IllegalArgumentException::class.java) { AdvancedPressureSettings(minWidth = 0f) }
        assertThrows(IllegalArgumentException::class.java) { AdvancedPressureSettings(maxWidth = 41f) }
        assertThrows(IllegalArgumentException::class.java) { AdvancedPressureSettings(minWidth = 2f, maxWidth = 1f) }
        AdvancedPressureSettings(0.99f, 1f, 40f, 40f)
    }

    @Test
    fun preferenceRoundTripPersistsIndependentPensAndLastEditedSource() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val preferences = AppPreferences(context)
        val original = preferences.brushSettings.first()
        try {
            val state = CanvasBrushState()
            state.penPresets[0].pressureSettings = AdvancedPressureSettings(0.2f, 0.8f, 2f, 10f)
            state.penPresets[1].pressureSettings = AdvancedPressureSettings(0.1f, 0.9f, 1f, 5f)
            state.markPenEdited(state.penPresets[1].id)
            preferences.setBrushSettings(state.snapshot())
            val restored = CanvasBrushState().apply { restore(AppPreferences(context).brushSettings.first()) }
            assertEquals(state.snapshot(), restored.snapshot())
            val added = restored.addPenPreset()
            assertEquals(restored.penPresets[1].pressureSettings, added.pressureSettings)
        } finally {
            preferences.setBrushSettings(original)
        }
    }

    @Test
    fun onlySelectedPenUsesItsOwnPressureSettingsAndCapturedBrushStaysImmutable() {
        val state = CanvasBrushState()
        val controller = CanvasBrushController(state, AppPreferences(RuntimeEnvironment.getApplication()))
        val first = state.penPresets[0]
        first.pressureSettings = AdvancedPressureSettings(0.2f, 0.8f, 2f, 10f)
        val captured = controller.currentBrush(ToolType.PEN)
        assertEquals(first.size * 10f, captured.size, 0f)
        assertEquals(PressureResponse(0.2f, 0.8f, 0.2f), captured.pressureResponse)
        first.pressureSettings = AdvancedPressureSettings(0.1f, 0.9f, 1f, 5f)
        assertNotEquals(captured, controller.currentBrush(ToolType.PEN))
        assertEquals(first.size * 10f, captured.size, 0f)
        for (preset in state.penPresets.drop(1)) {
            state.selectedPenPresetId = preset.id
            assertEquals(preset.size, controller.currentBrush(ToolType.PEN).size, 0f)
            assertEquals(PressureResponse(), controller.currentBrush(ToolType.PEN).pressureResponse)
        }
        state.selectedPenPresetId = first.id
        assertEquals(first.size, controller.currentBrush(ToolType.SHAPES).size, 0f)
        assertEquals(PressureResponse(), controller.currentBrush(ToolType.SHAPES).pressureResponse)
        assertEquals(state.selectedHighlighterPreset().size, controller.currentBrush(ToolType.HIGHLIGHTER).size, 0f)
    }

    @Test
    fun legacyGlobalSettingsMigrateOnceWithoutOverwritingPerPenSettings() {
        val profile = AdvancedPressureSettings(0.2f, 0.8f, 2f, 10f)
        val state = CanvasBrushState().apply {
            restore(CanvasBrushState().snapshot().copy(version = 2).migratePressureSettings(profile))
        }
        assertEquals(List(3) { profile }, state.penPresets.map { it.pressureSettings })
        state.penPresets[1].pressureSettings = AdvancedPressureSettings()
        assertEquals(state.snapshot(), state.snapshot().migratePressureSettings(profile))
    }

    @Test
    fun legacyStrokeWireFormatDefaultsToOldPressureResponse() {
        val legacy = LegacyStroke(7, listOf(PointData(1f, 2f, 0.5f, 0)), 0xFF000000.toInt(), 5f, 0, pageIndex = 0)
        val decoded = ProtoBuf.decodeFromByteArray(StrokeData.serializer(), ProtoBuf.encodeToByteArray(LegacyStroke.serializer(), legacy))
        assertEquals(5f, decoded.width, 0f)
        assertEquals(PressureResponse(), decoded.pressureResponse)
        val updated = decoded.copy(width = 30f, pressureResponse = PressureResponse(0.2f, 0.8f, 0.2f))
        assertEquals(updated, ProtoBuf.decodeFromByteArray(StrokeData.serializer(), ProtoBuf.encodeToByteArray(StrokeData.serializer(), updated)))
    }

    @Serializable
    private data class LegacyStroke(
        val id: Int, val points: List<PointData>, val color: Int, val width: Float, val toolType: Int,
        val penMode: Int = 0, val epsilon: Float = 0.1f, val strokeUnitLengthCm: Float = -1f,
        val pageIndex: Int, val pageId: Long = 0L,
        val coordinateSpace: com.lavacrafter.notes.model.StrokeCoordinateSpace = com.lavacrafter.notes.model.StrokeCoordinateSpace.DocumentGlobal,
    )
}
