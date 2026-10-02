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
    fun preferenceRoundTripPersistsAllFourEndpoints() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val preferences = AppPreferences(context)
        val original = preferences.advancedPressureSettings.first()
        try {
            val settings = AdvancedPressureSettings(0.2f, 0.8f, 2f, 10f)
            preferences.setAdvancedPressureSettings(settings)
            assertEquals(settings, AppPreferences(context).advancedPressureSettings.first())
        } finally {
            preferences.setAdvancedPressureSettings(original)
        }
    }

    @Test
    fun allThreePensScaleButShapesAndHighlighterKeepTheirBrushes() {
        val state = CanvasBrushState()
        val presets = state.snapshot()
        val controller = CanvasBrushController(state, AppPreferences(RuntimeEnvironment.getApplication()))
        state.advancedPressureSettings = AdvancedPressureSettings(0.2f, 0.8f, 2f, 10f)
        for (preset in state.penPresets) {
            state.selectedPenPresetId = preset.id
            val captured = controller.currentBrush(ToolType.PEN)
            assertEquals(preset.size * 10f, captured.size, 0f)
            assertEquals(PressureResponse(0.2f, 0.8f, 0.2f), captured.pressureResponse)
            val shape = controller.currentBrush(ToolType.SHAPES)
            assertEquals(preset.size, shape.size, 0f)
            assertEquals(PressureResponse(), shape.pressureResponse)
            state.advancedPressureSettings = AdvancedPressureSettings(0.1f, 0.9f, 1f, 5f)
            assertNotEquals(captured, controller.currentBrush(ToolType.PEN))
            assertEquals(preset.size * 10f, captured.size, 0f)
            state.advancedPressureSettings = AdvancedPressureSettings(0.2f, 0.8f, 2f, 10f)
        }
        assertEquals(state.selectedHighlighterPreset().size, controller.currentBrush(ToolType.HIGHLIGHTER).size, 0f)
        assertEquals(presets.penPresets, state.snapshot().penPresets)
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
