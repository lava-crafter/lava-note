// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ProfileClosedMemoryDiagnosticEventTest {
    private val header = mapOf<String, Any?>(
        "runId" to "run-1", "iteration" to 1, "processId" to 42, "processStartTicks" to "ticks",
    )
    private val memory = mapOf<String, Any?>("heap" to 123)

    private fun event(
        mode: ProfileMemoryDiagnosticMode = ProfileMemoryDiagnosticMode.FULL,
        kind: String = "checkpoint",
        stage: String = "closed",
        cycle: Int = 2,
        identity: Map<String, Any?> = header,
        diagnosticMemory: Map<String, Any?>? = memory,
    ) = profileClosedMemoryDiagnosticEvent(mode, kind, stage, cycle, identity, diagnosticMemory)

    @Test fun rejectsDisabledWrongKindStageNullAndOutOfRange() {
        assertNull(event(mode = ProfileMemoryDiagnosticMode.NONE))
        assertNull(event(kind = "sample"))
        assertNull(event(stage = "open"))
        assertNull(event(diagnosticMemory = null))
        assertNull(event(cycle = -3))
        assertNull(event(cycle = 30))
    }

    @Test fun rejectsInvalidIdentity() {
        for ((key, value) in listOf(
            "runId" to "", "iteration" to 0, "processId" to 0, "processStartTicks" to null,
            "processStartTicks" to "",
        )) {
            assertNull(event(identity = header + (key to value)))
        }
        assertNull(event(identity = header - "runId"))
        assertNull(event(identity = header + ("iteration" to "1")))
        assertNull(event(identity = header + ("processId" to "42")))
    }

    @Test fun emitsMemoryOnlyAndFullDiagnosticWithoutCopyingMemory() {
        for (mode in listOf(ProfileMemoryDiagnosticMode.MEMORY_ONLY, ProfileMemoryDiagnosticMode.FULL)) {
            val result = event(mode = mode)!!
            assertSame(memory, result["lifecycleDiagnosticMemory"])
            assertEquals(mode.wireName, result["diagnosticMode"])
            assertEquals("memory-closed-diagnostic", result["event"])
            assertEquals("incremental-late-diagnostic-not-acceptance", result["scope"])
            assertEquals(header["runId"], result["runId"])
            assertEquals(2, result["cycle"])
        }
    }

    @Test fun includesBothWarmupsAndEveryFormalEndpointWithoutDiagnosticReads() {
        for (cycle in -2..29) {
            val result = event(mode = ProfileMemoryDiagnosticMode.MEMORY_ONLY, cycle = cycle)!!
            assertEquals(cycle, result["cycle"])
            assertSame(memory, result["lifecycleDiagnosticMemory"])
            assertEquals(header["processId"], result["processId"])
            assertEquals(header["processStartTicks"], result["processStartTicks"])
        }
    }
}
