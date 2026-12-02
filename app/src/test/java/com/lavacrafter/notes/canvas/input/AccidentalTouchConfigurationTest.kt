// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccidentalTouchConfigurationTest {
    @Test
    fun calibratedThresholdsAreScopedToSamsungSmX730Android16() {
        val configuration = AccidentalTouchConfiguration.forDevice("Samsung", "SM-X730", 36)

        assertEquals(AccidentalTouchDeviceProfile.SamsungSmX730Android16, configuration.deviceProfile)
        assertTrue(configuration.shapeHeuristicsEnabled)
        assertEquals(48L, configuration.admissionConfirmationTimeMs)
    }

    @Test
    fun unknownAndOlderDevicesUseConservativeSignalsOnly() {
        assertFalse(AccidentalTouchConfiguration.forDevice("Google", "Pixel Tablet", 36).shapeHeuristicsEnabled)
        assertFalse(AccidentalTouchConfiguration.forDevice("Samsung", "SM-X730", 35).shapeHeuristicsEnabled)
        assertFalse(AccidentalTouchConfiguration.forDevice("Samsung", "SM-X730", 37).shapeHeuristicsEnabled)
        assertFalse(AccidentalTouchConfiguration.forDevice("Samsung", "SM-X999", 36).shapeHeuristicsEnabled)
    }
}
