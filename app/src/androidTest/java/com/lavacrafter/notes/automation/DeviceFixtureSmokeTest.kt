// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@LargeTest
@RunWith(AndroidJUnit4::class)
class DeviceFixtureSmokeTest {
    @Test
    fun fixtureSeedsDeterministicDataAndWritesArtifacts() {
        val fixture = DeviceTestFixture()
        val testId = "FIXTURE-SMOKE-01"
        fixture.reset(TestRun.runId, testId)
        val folderIds = fixture.seedFolderChain(TestRun.runId, testId, depth = 3)
        fixture.seedNote(TestRun.runId, testId, "Automated smoke note", folderIds.last())
        val snapshot = fixture.writeStateSnapshot(TestRun.runId, testId, "fixture-smoke")

        assertTrue(snapshot.isFile)
        assertTrue(snapshot.readText().contains("Automated smoke note"))
        assertTrue(File(fixture.context.filesDir, "test-artifacts/events.jsonl").isFile)
    }
}
