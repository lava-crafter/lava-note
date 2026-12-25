// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import org.junit.Test
import org.junit.runner.RunWith

@LargeTest
@RunWith(AndroidJUnit4::class)
class TrashWorkspacePrepareTest {
    @Test
    fun persistsWorkspaceWithTrashedNoteForColdStartReconciliation() {
        val fixture = DeviceTestFixture()
        val testId = "WORKSPACE-TRASH-PREPARE-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(
            TestRun.runId,
            testId,
            title = "Deleted workspace note",
            // Not longer ago than Trash keeps things: the app deletes those when it starts.
            deletedAt = System.currentTimeMillis(),
        )
        fixture.seedWorkspace(TestRun.runId, testId, "Trash workspace", listOf(noteId))
    }
}
