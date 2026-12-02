// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileNativeConstructionDiagnosticTest {
    private fun resolve(installed: String? = ProfileNativeConstructionDiagnostic.CONTRACT, requested: Boolean = true,
        id: String = "com.lavacrafter.notes.profile", debug: Boolean = true, kind: String = "memory",
        panes: Int = 3, density: Int = 5000, acceptance: String = "phase41c-lifecycle",
        references: Boolean = true, mode: String = "memory-only", calibration: String? = null,
        window: String? = null, interfering: Boolean = false) = ProfileNativeConstructionDiagnostic.resolve(
            installed, requested, id, debug, kind, panes, density, acceptance, references, mode,
            calibration, window, interfering)

    @Test fun `normal entry does not enable or require counters`() {
        assertFalse(resolve(installed = null, requested = false, debug = false, kind = "other"))
    }
    @Test fun `exact original diagnostic accepted`() { assertTrue(resolve()) }
    @Test fun `independent import does not install a counter`() {
        assertFalse(resolve(kind = "memory-fixture-import", requested = false))
    }
    @Test fun `candidate alone cannot fall into acceptance`() {
        assertThrows(IllegalArgumentException::class.java) { resolve(requested = false) }
        assertThrows(IllegalArgumentException::class.java) { resolve(installed = null) }
    }
    @Test fun `not release or nondebuggable`() {
        assertThrows(IllegalArgumentException::class.java) { resolve(id = "com.lavacrafter.notes") }
        assertThrows(IllegalArgumentException::class.java) { resolve(debug = false) }
    }
    @Test fun `no changed input or shortened window`() {
        assertThrows(IllegalArgumentException::class.java) { resolve(panes = 1) }
        assertThrows(IllegalArgumentException::class.java) { resolve(density = 1000) }
        assertThrows(IllegalArgumentException::class.java) { resolve(window = "native-owner") }
        assertThrows(IllegalArgumentException::class.java) { resolve(calibration = "checkpoints-only") }
    }
    @Test fun `no observer health or other workloads`() {
        assertThrows(IllegalArgumentException::class.java) { resolve(interfering = true) }
        assertThrows(IllegalArgumentException::class.java) { resolve(kind = "native-model-isolation-v2") }
    }
    @Test fun `diagnostic mode and original lifecycle mandatory`() {
        assertThrows(IllegalArgumentException::class.java) { resolve(mode = "full") }
        assertThrows(IllegalArgumentException::class.java) { resolve(references = false) }
        assertThrows(IllegalArgumentException::class.java) { resolve(acceptance = "joint") }
    }
}
