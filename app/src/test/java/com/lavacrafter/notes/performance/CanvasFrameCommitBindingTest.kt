// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.performance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Phase 9 record §12.12: a commit callback armed before a draw belongs to that draw's traversal, not the next one. */
class CanvasFrameCommitBindingTest {
    @Test fun theDrawBindsItsOwnTokenToTheSlotArmedBeforeIt() {
        val binding = CanvasFrameCommitBinding()
        val slot = binding.arm()
        assertEquals(0L, slot.frameToken)
        binding.bind(33L)
        assertEquals(33L, slot.frameToken)
        // The next traversal's token never reaches the earlier slot.
        val next = binding.arm()
        binding.bind(34L)
        assertEquals(33L, slot.frameToken)
        assertEquals(34L, next.frameToken)
    }

    @Test fun aCancelledDrawLeavesItsSlotUnboundAndTheNextDrawTakesOnlyItsOwn() {
        val binding = CanvasFrameCommitBinding()
        val cancelled = binding.arm()
        val drawn = binding.arm()
        binding.bind(7L)
        assertEquals(0L, cancelled.frameToken)
        assertEquals(7L, drawn.frameToken)
    }

    @Test fun aDrawWithoutAnArmedSlotBindsNothing() {
        val binding = CanvasFrameCommitBinding()
        assertNull(binding.bind(5L))
        val slot = binding.arm()
        binding.clear()
        assertNull(binding.bind(6L))
        assertEquals(0L, slot.frameToken)
    }

    @Test fun theSnapshotNamesTheBinding() {
        val recorder = CanvasMeasurementRecorder({ 0L })
        assertEquals("pre-draw-v1", recorder.snapshot()["frameCommitBinding"])
    }
}
