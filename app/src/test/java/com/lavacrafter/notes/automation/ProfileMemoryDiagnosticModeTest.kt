// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.*
import org.junit.Test

class ProfileMemoryDiagnosticModeTest {
    @Test fun defaultOffNeverInvokesDiagnosticReaders() {
        val mode = ProfileMemoryDiagnosticMode.resolve(false, null)
        assertEquals(ProfileMemoryDiagnosticMode.NONE, mode)
        assertFalse(mode.referencesEnabled)
        assertFalse(mode.gcProgressEnabled)
        assertFalse(mode.closeFrameEnabled)
        assertFalse(mode.nativePointerObserverEnabled(false))
        try {
            mode.nativePointerObserverEnabled(true)
            fail("Accepted native pointer diagnostics in NONE mode")
        } catch (_: IllegalArgumentException) { }
        assertNull(mode.captureMemory("checkpoint", "closed") { error("disabled") })
        assertNull(mode.captureReferences("checkpoint") { error("disabled") })
    }

    @Test fun memoryOnlyReadsOncePerCloseAndDisablesEveryOtherProbe() {
        val mode = ProfileMemoryDiagnosticMode.resolve(true, "memory-only")
        var memoryReads = 0
        var referenceReads = 0
        for (cycle in -2 until 30) {
            for (stage in listOf("open", "cold", "warm", "scale675", "scale10", "edit", "hidden", "restored", "trim", "closed")) {
                for (kind in listOf("sample", "checkpoint")) {
                    mode.captureMemory(kind, stage) { ++memoryReads }
                    mode.captureReferences(kind) { ++referenceReads }
                }
            }
        }
        assertEquals(32, memoryReads)
        assertEquals(0, referenceReads)
        assertFalse(mode.gcProgressEnabled)
        assertFalse(mode.closeFrameEnabled)
        try {
            mode.nativePointerObserverEnabled(true)
            fail("Accepted native pointer diagnostics in MEMORY_ONLY mode")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun fullPreservesExistingCheckpointReadersAndGcFrameFlags() {
        val mode = ProfileMemoryDiagnosticMode.resolve(true, null)
        assertEquals(ProfileMemoryDiagnosticMode.FULL, mode)
        assertEquals("memory", mode.captureMemory("checkpoint", "warm") { "memory" })
        assertEquals("refs", mode.captureReferences("checkpoint") { "refs" })
        assertNull(mode.captureMemory("sample", "closed") { error("sample") })
        assertNull(mode.captureReferences("sample") { error("sample") })
        assertTrue(mode.gcProgressEnabled)
        assertTrue(mode.closeFrameEnabled)
        assertTrue(mode.nativePointerObserverEnabled(true))
        assertFalse(mode.nativePointerObserverEnabled(false))
    }

    @Test fun unknownModesOrMemoryOnlyWithoutDiagnosticMarkerAreRejected() {
        for ((enabled, requested) in listOf(true to "none", true to "unknown", false to "memory-only", false to "unknown")) {
            try {
                ProfileMemoryDiagnosticMode.resolve(enabled, requested)
                fail("Accepted incompatible diagnostic mode $enabled/$requested")
            } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun graphicsRetirementRequiresExplicitDiagnosticsButNotFullReferenceReaders() {
        for (mode in ProfileMemoryDiagnosticMode.entries) assertFalse(mode.graphicsRetirementEnabled(false))
        assertTrue(ProfileMemoryDiagnosticMode.FULL.graphicsRetirementEnabled(true))
        assertTrue(ProfileMemoryDiagnosticMode.MEMORY_ONLY.graphicsRetirementEnabled(true))
        try {
            ProfileMemoryDiagnosticMode.NONE.graphicsRetirementEnabled(true)
            fail("Accepted Graphics observer without diagnostics")
        } catch (_: IllegalArgumentException) { }
    }
}
