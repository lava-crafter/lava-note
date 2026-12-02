// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import org.junit.Test
import org.junit.runner.RunWith

/** Persists a workspace before the host runner force-stops and relaunches the app. */
@LargeTest
@RunWith(AndroidJUnit4::class)
class WorkspaceRecoveryPrepareTest {
    @Test
    fun persistsWorkspaceForColdStartRecovery() {
        val fixture = DeviceTestFixture()
        val testId = "WORKSPACE-RECOVERY-PREPARE-01"
        fixture.reset(TestRun.runId, testId)
        val firstNote = fixture.seedNote(TestRun.runId, testId, "Recovery first")
        val secondNote = fixture.seedNote(TestRun.runId, testId, "Recovery second")
        fixture.seedWorkspace(
            runId = TestRun.runId,
            testId = testId,
            name = "Recovery workspace",
            noteIds = listOf(firstNote, secondNote),
        )
        fixture.writeStateSnapshot(TestRun.runId, testId, "workspace-recovery-prepared")
    }
}
