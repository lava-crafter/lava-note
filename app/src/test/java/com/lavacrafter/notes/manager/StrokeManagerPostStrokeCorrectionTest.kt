// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.manager

import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.PenMode
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class StrokeManagerPostStrokeCorrectionTest {
    private val pen = Brush(type = ToolType.PEN, color = 0xff000000.toInt(), size = 4f)

    @Test
    fun handwritingPenModesUseThePublicPressurePenFamily() {
        PenMode.entries.filterNot { it == PenMode.SHARP_SHAPE }.forEach { penMode ->
            val brush = pen.copy(penMode = penMode)

            assertEquals(InkBrushFamilyKind.PRESSURE_PEN, inkBrushFamilyKind(brush))
        }
    }

    @Test
    fun recognizedShapesUseDedicatedSharpTipFamily() {
        val brush = pen.copy(penMode = PenMode.SHARP_SHAPE)

        assertEquals(InkBrushFamilyKind.SHARP_SHAPE, inkBrushFamilyKind(brush))
    }

    @Test
    fun legacyPenModeStorageCodesStillRoundTrip() {
        PenMode.entries.forEach { penMode ->
            assertEquals(penMode, PenMode.fromStorageValue(penMode.storageValue))
        }
        assertEquals(PenMode.FOUNTAIN_PEN, PenMode.fromStorageValue(-1))
    }

    @Test
    fun pointPersistenceRetainsPressureWithoutDecimalQuantization() {
        val point = StrokePoint(
            x = 10.123f,
            y = 20.987f,
            pressure = 0.2537f,
            elapsedTimeMillis = 12L,
        )

        val persisted = pointDataFromStrokePoint(point)

        assertEquals(point.pressure, persisted.p, 0f)
        assertEquals(10.12f, persisted.x, 0.001f)
        assertEquals(20.99f, persisted.y, 0.001f)
    }

    @Test
    fun disabledCorrectionPreservesRawSampleExceptForPressureClamping() {
        val raw = InputSample(
            x = 12.5f,
            y = 24.5f,
            pressure = 1.5f,
            tiltRadians = 0.2f,
            orientationRadians = 0.8f,
            elapsedTimeMillis = 42L,
        )

        val processed = StrokeManager().processInputSample(
            raw = raw,
            brush = pen,
            isStylusLike = true,
            previousState = null,
            postStrokeCorrectionEnabled = false,
        ).sample

        assertEquals(raw.x, processed.x, 0f)
        assertEquals(raw.y, processed.y, 0f)
        assertEquals(1f, processed.pressure, 0f)
        assertEquals(raw.tiltRadians, processed.tiltRadians, 0f)
        assertEquals(raw.orientationRadians, processed.orientationRadians, 0f)
        assertEquals(raw.elapsedTimeMillis, processed.elapsedTimeMillis)
    }

    @Test
    fun enabledCorrectionRetainsPressureCurve() {
        val raw = InputSample(10f, 20f, 0.25f, 0.1f, 0.2f, 0L)
        val manager = StrokeManager()

        val disabledPressure = manager.processInputSample(
            raw, pen, isStylusLike = true, previousState = null, postStrokeCorrectionEnabled = false,
        ).sample.pressure
        val enabledPressure = manager.processInputSample(
            raw, pen, isStylusLike = true, previousState = null, postStrokeCorrectionEnabled = true,
        ).sample.pressure

        assertEquals(0.25f, disabledPressure, 0f)
        assertEquals(0.5f, enabledPressure, 0.0001f)
        assertNotEquals(disabledPressure, enabledPressure)
    }

    @Test
    fun persistenceUsesTheActualProcessedPointsWithoutReprocessing() {
        val raw = InputSample(10f, 20f, 0.25f, 0.1f, 0.2f, 0L)
        val manager = StrokeManager()
        val processed = manager.processInputSample(
            raw, pen, isStylusLike = true, previousState = null, postStrokeCorrectionEnabled = true,
        ).sample
        val stroke = Stroke(
            id = 1,
            brush = pen,
            inkStroke = allocateWithoutConstructor(androidx.ink.strokes.Stroke::class.java),
            points = listOf(
                StrokePoint(
                    processed.x,
                    processed.y,
                    processed.pressure,
                    processed.elapsedTimeMillis,
                    processed.tiltRadians,
                    processed.orientationRadians,
                ),
            ),
            pageIndex = 0,
        )

        val persisted = manager.toStrokeData(stroke)

        assertEquals(processed.x, persisted.points.single().x, 0f)
        assertEquals(processed.y, persisted.points.single().y, 0f)
        assertEquals(processed.pressure, persisted.points.single().p, 0.000001f)
        assertEquals(processed.tiltRadians, persisted.points.single().tiltRadians, 0f)
        assertEquals(processed.orientationRadians, persisted.points.single().orientationRadians, 0f)
        assertEquals(processed.elapsedTimeMillis, persisted.points.single().t)
    }

    @Test
    fun sdkStrokeInputsPopulateLegacyCompatibilityPoints() {
        val sourceInputs = listOf(
            InputSample(1f, 2f, 0.3f, 0.1f, 0.2f, 0L),
            InputSample(3f, 4f, 0.7f, 0.2f, 0.4f, 8L),
        )

        val compatibilityPoints = buildCompatibilityStrokePoints(sourceInputs.size, sourceInputs::get)

        assertEquals(sourceInputs.size, compatibilityPoints.size)
        sourceInputs.zip(compatibilityPoints).forEach { (expected, actual) ->
            assertEquals(expected.x, actual.x, 0f)
            assertEquals(expected.y, actual.y, 0f)
            assertEquals(expected.pressure, actual.pressure, 0f)
            assertEquals(expected.elapsedTimeMillis, actual.elapsedTimeMillis)
            assertEquals(expected.tiltRadians, actual.tiltRadians, 0f)
            assertEquals(expected.orientationRadians, actual.orientationRadians, 0f)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null) as sun.misc.Unsafe
        return unsafe.allocateInstance(clazz) as T
    }
}
