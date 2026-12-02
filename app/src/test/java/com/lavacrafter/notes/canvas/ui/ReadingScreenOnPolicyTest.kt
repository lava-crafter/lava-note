// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ReadingScreenOnPolicyTest {
    @Test
    fun powerSaverAndLowBatteryOverrideUserPreference() {
        assertEquals(
            ReadingScreenOnStatus.DisabledByPowerSaver,
            ReadingScreenOnPolicy.resolve(
                enabledByUser = true,
                environment = ReadingPowerEnvironment(powerSaveMode = true, batteryPercent = 80, charging = false),
                interactionTimedOut = false,
            ),
        )
        assertEquals(
            ReadingScreenOnStatus.DisabledByLowBattery,
            ReadingScreenOnPolicy.resolve(
                enabledByUser = true,
                environment = ReadingPowerEnvironment(powerSaveMode = false, batteryPercent = 15, charging = false),
                interactionTimedOut = false,
            ),
        )
        assertEquals(
            ReadingScreenOnStatus.Active,
            ReadingScreenOnPolicy.resolve(
                enabledByUser = true,
                environment = ReadingPowerEnvironment(powerSaveMode = false, batteryPercent = 5, charging = true),
                interactionTimedOut = false,
            ),
        )
    }

    @Test
    fun userChoiceAndInteractionTimeoutAreReported() {
        val normal = ReadingPowerEnvironment(powerSaveMode = false, batteryPercent = 80, charging = false)
        assertEquals(
            ReadingScreenOnStatus.DisabledByUser,
            ReadingScreenOnPolicy.resolve(false, normal, interactionTimedOut = false),
        )
        assertEquals(
            ReadingScreenOnStatus.InteractionTimedOut,
            ReadingScreenOnPolicy.resolve(true, normal, interactionTimedOut = true),
        )
    }
}
