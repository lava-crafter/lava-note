// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileRealPressureProtocolTest {
    private fun control() = mapOf("contract" to ProfileRealPressureProtocol.CONTRACT,
        "runId" to "rp-1", "iteration" to 1, "processId" to 123, "processStartTicks" to "456", "state" to "stopped")

    @Test fun `control is bound to the exact measured process`() {
        assertEquals("stopped", ProfileRealPressureProtocol.validateControl(control(), "rp-1", 1, 123, "456"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `old process control is rejected`() {
        ProfileRealPressureProtocol.validateControl(control(), "rp-1", 1, 123, "457")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `unknown state is rejected`() {
        ProfileRealPressureProtocol.validateControl(control() + ("state" to "resume"), "rp-1", 1, 123, "456")
    }
}
