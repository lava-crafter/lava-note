// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.graphics.Color
import androidx.ink.strokes.StrokeInput
import com.lavacrafter.notes.data.AdvancedPressureSettings
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.PenMode
import com.lavacrafter.notes.model.PressureResponse
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import com.lavacrafter.notes.data.StrokeData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test

@OptIn(ExperimentalSerializationApi::class)
class AdvancedPressureInkDeviceTest {
    private val manager = StrokeManager()

    @Test
    fun nativeInkGeometryMatchesCalibratedPressureAndFixedWidth() {
        val settings = AdvancedPressureSettings(0.2f, 0.8f, 2f, 10f)
        val brush = Brush(color = Color.BLACK, size = 30f, penMode = PenMode.FOUNTAIN_PEN, pressureResponse = settings.response)
        listOf(0.1f to 6f, 0.2f to 6f, 0.5f to 18f, 0.8f to 30f, 0.9f to 30f, StrokeInput.NO_PRESSURE to 30f).forEach { (pressure, width) ->
            assertEquals("pressure=$pressure", width, stroke(brush, pressure).bounds!!.height(), 0.03f)
        }
        val fixed = brush.copy(size = 6f, pressureResponse = PressureResponse(0.2f, 0.8f, 1f))
        for (pressure in listOf(0f, 0.5f, 1f)) assertEquals(6f, stroke(fixed, pressure).bounds!!.height(), 0.03f)
        val smallest = fixed.copy(size = 0.0625f)
        assertEquals(0.0625f, stroke(smallest, 0.5f).bounds!!.height(), 0.03f)
    }

    @Test
    fun serializedHistoricalStrokeRetainsItsGeometryAndCopySnapshot() {
        val brush = Brush(color = Color.BLACK, size = 30f, pressureResponse = PressureResponse(0.2f, 0.8f, 0.2f))
        val original = stroke(brush, 0.5f)
        val data = manager.toStrokeData(original)
        val stored = ProtoBuf.decodeFromByteArray(StrokeData.serializer(), ProtoBuf.encodeToByteArray(StrokeData.serializer(), data))
        manager.createInkBrush(brush.copy(size = 50f, pressureResponse = PressureResponse(0.1f, 0.9f, 0.5f)))
        val restored = requireNotNull(manager.buildStrokeFromData(stored))
        assertEquals(brush.pressureResponse, restored.brush.pressureResponse)
        assertEquals(original.bounds!!.height(), restored.bounds!!.height(), 0.001f)
        val translated = requireNotNull(manager.buildStrokeFromData(stored, 99, 10f, 20f))
        assertEquals(restored.brush, translated.brush)
        assertEquals(restored.bounds!!.height(), translated.bounds!!.height(), 0.001f)
        assertEquals(20f, translated.bounds!!.top - restored.bounds!!.top, 0.001f)
    }

    @Test
    fun changedSnapshotInvalidatesTheExistingInkBrushCache() {
        val backend = com.lavacrafter.notes.ink.AndroidxInkBackend(manager)
        val brush = Brush(color = Color.BLACK, size = 30f)
        val first = backend.createInkBrush(brush)
        val next = backend.createInkBrush(brush.copy(pressureResponse = PressureResponse(0.2f, 0.8f, 0.2f)))
        assertNotSame(first, next)
    }

    private fun stroke(brush: Brush, pressure: Float) = requireNotNull(manager.buildStrokeFromPoints(
        strokeId = manager.allocateStrokeId(), brush = brush,
        points = (0..20).map { StrokePoint(it * 10f, 50f, pressure, it * 16L) }, pageIndex = 0,
    ))
}
