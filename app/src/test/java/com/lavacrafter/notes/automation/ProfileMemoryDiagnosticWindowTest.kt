package com.lavacrafter.notes.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ProfileMemoryDiagnosticWindowTest {
    @Test fun defaultAndNonePreserveProductionCycles() {
        val mode = ProfileMemoryDiagnosticMode.MEMORY_ONLY
        listOf(null, "none").forEach { requested ->
            val window = ProfileMemoryDiagnosticWindow.resolve(requested, mode, appDebuggable = false)
            assertEquals(-2, window.firstCycle)
            assertEquals(30, window.endExclusive)
            assertEquals(2, window.warmupCycles)
        }
    }

    @Test fun singleCycleHasOneCycleAndNoWarmup() {
        val window = ProfileMemoryDiagnosticWindow.resolve(
            "single-cycle", ProfileMemoryDiagnosticMode.MEMORY_ONLY, appDebuggable = true,
        )
        assertEquals(0, window.firstCycle)
        assertEquals(1, window.endExclusive)
        assertEquals(0, window.warmupCycles)
    }

    @Test fun singleCycleRejectsNonDebugAndOtherModes() {
        assertThrows(IllegalArgumentException::class.java) {
            ProfileMemoryDiagnosticWindow.resolve("single-cycle", ProfileMemoryDiagnosticMode.MEMORY_ONLY, false)
        }
        listOf(ProfileMemoryDiagnosticMode.FULL, ProfileMemoryDiagnosticMode.NONE).forEach { mode ->
            assertThrows(IllegalArgumentException::class.java) {
                ProfileMemoryDiagnosticWindow.resolve("single-cycle", mode, true)
            }
        }
    }

    @Test fun unknownAndEmptyRequestsAreRejected() {
        listOf("", "unknown").forEach { requested ->
            assertThrows(IllegalArgumentException::class.java) {
                ProfileMemoryDiagnosticWindow.resolve(requested, ProfileMemoryDiagnosticMode.MEMORY_ONLY, true)
            }
        }
    }
}
