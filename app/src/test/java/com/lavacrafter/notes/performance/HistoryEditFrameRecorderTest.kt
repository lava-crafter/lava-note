// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.performance

import org.junit.Assert.*
import org.junit.Test

class HistoryEditFrameRecorderTest {
    @Test fun boundedEvidenceKeepsFailuresAndImmutableSnapshots() {
        val recorder = HistoryEditFrameRecorder(1)
        val draw = HistoryEditFrameRecorder.Draw(1, "main", 3, 12, 10, 15,
            20, 50, 5, 20, true, 42, false)
        recorder.draw(draw)
        val old = recorder.snapshot()
        recorder.draw(draw.copy(revision = 4))
        val edit = HistoryEditFrameRecorder.Edit(1, "main", 2, 3, 10, 60, true, 42)
        recorder.edit(edit); recorder.edit(edit.copy(targetRemoved = false))
        assertEquals(2, recorder.overflowCount)
        assertEquals(listOf(draw), recorder.snapshot().first)
        assertEquals(listOf(edit), recorder.snapshot().second)
        assertTrue(old.second.isEmpty())
    }

    @Test fun absentOptInRemainsDisabledInDebug() {
        CanvasPerformanceMetrics.enableEditFrames(true)
        assertNull(CanvasPerformanceMetrics.editFrames)
        CanvasPerformanceMetrics.enableEditFrames(false)
    }
}
