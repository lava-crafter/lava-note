// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.*
import org.junit.Test

class ProfileMemoryCalibrationModeTest {
    @Test fun defaultPreservesOriginalSamplerAndDisablesCostReaders() {
        for (diagnostics in ProfileMemoryDiagnosticMode.entries) {
            val mode = ProfileMemoryCalibrationMode.resolve(null, diagnostics)
            assertEquals(ProfileMemoryCalibrationMode.NONE, mode)
            assertTrue(mode.periodicSamples)
            assertFalse(mode.enabled)
        }
    }

    @Test fun armsOnlyChangePeriodicSamplingNotCheckpointCollection() {
        val heavy = ProfileMemoryCalibrationMode.resolve("standard", ProfileMemoryDiagnosticMode.MEMORY_ONLY)
        val light = ProfileMemoryCalibrationMode.resolve("checkpoints-only", ProfileMemoryDiagnosticMode.MEMORY_ONLY)
        assertTrue(heavy.enabled)
        assertTrue(light.enabled)
        assertTrue(heavy.periodicSamples)
        assertFalse(light.periodicSamples)
    }

    @Test fun unregisteredModesAndNonDiagnosticArmsFailClosed() {
        for (diagnostics in ProfileMemoryDiagnosticMode.entries) {
            for (name in listOf("standard", "checkpoints-only", "unknown", "")) {
                if (diagnostics == ProfileMemoryDiagnosticMode.MEMORY_ONLY && name in listOf("standard", "checkpoints-only")) continue
                try {
                    ProfileMemoryCalibrationMode.resolve(name, diagnostics)
                    fail("Accepted $name/$diagnostics")
                } catch (_: IllegalArgumentException) { }
            }
        }
    }
}
