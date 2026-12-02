// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import org.junit.Test
import org.junit.runner.RunWith

/** Prepares a deterministic note before the host script hands control to a physical S Pen user. */
@LargeTest
@RunWith(AndroidJUnit4::class)
class DeviceFixtureGuidedStylusPrepareTest {
    @Test
    fun preparesCanvasForPhysicalStylusSession() {
        val fixture = DeviceTestFixture()
        val testId = "STYLUS-GUIDED-PREPARE-01"
        fixture.reset(TestRun.runId, testId)
        fixture.seedNote(TestRun.runId, testId, "Physical stylus guided note")
        DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "stylus", "canvas-ready-for-operator")
    }
}
