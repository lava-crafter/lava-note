// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.performance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RenderNotificationProbeTest {
    @Test fun queuedAttemptKeepsItsOwnerAndOriginAcrossDemandReuse() {
        val recorder = CanvasMeasurementRecorder({ 100L })
        val probe = RenderTaskProbe("pdf", "original", { recorder }, { 100L })
        probe.queued("tile", 1, 100, "VISIBLE_HIGH")
        probe.ownerId = "new-owner"
        probe.queued("tile", 2, 100, "VISIBLE_HIGH")
        probe.event("tile", 2, "admitted")
        val token = probe.notificationToken("tile", 2)!!
        assertEquals("original", token.owner)
        assertEquals(2L, token.revision)
        val tasks = recorder.snapshot()["tasks"] as List<*>
        assertEquals(2, tasks.size)
        val admitted = tasks[1] as Map<*, *>
        assertEquals("original", admitted["ownerId"])
        assertEquals(1L, admitted["queuedDemandRevision"])
        assertEquals(token.taskId, admitted["taskId"])
        probe.closeAttempt("tile")
        assertNull(probe.notificationToken("tile", 2))
    }

    /** Two visible pages acknowledge alternately: unchanged evidence per page must not record again. */
    @Test fun transitionPendingDeduplicatesPerPage() {
        val recorder = CanvasMeasurementRecorder({ 100L })
        val probe = RenderTaskProbe("ink", "owner", { recorder }, { 100L })
        val first = mapOf("successfulDraws" to 3)
        val second = mapOf("successfulDraws" to 5)
        repeat(50) {
            probe.transitionPending(1L, 7, "REMOVE", first)
            probe.transitionPending(2L, 7, "REMOVE", second)
        }
        probe.transitionPending(1L, 7, "REMOVE", second)
        fun pending() = (recorder.snapshot()["tasks"] as List<*>).count { (it as Map<*, *>)["stage"] == "transition-pending" }
        assertEquals(3, pending())
        probe.transitionFinished(7, "REMOVE")
        probe.transitionPending(2L, 8, "REMOVE", second)
        assertEquals(4, pending())
    }

    @Test fun scopedTokensSurviveNestedCallbacksAndAreClearedOnFailure() {
        val outer = RenderNotificationToken("pdf", "old-owner", 7, 1)
        val inner = RenderNotificationToken("ink", "other-owner", 9, 2)
        try {
            RenderNotificationProbe.trace(outer) {
                assertEquals(outer, RenderNotificationProbe.current())
                RenderNotificationProbe.trace(inner) { assertEquals(inner, RenderNotificationProbe.current()) }
                assertEquals(outer, RenderNotificationProbe.current())
                throw IllegalStateException("callback failed")
            }
        } catch (_: IllegalStateException) { }
        assertNull(RenderNotificationProbe.current())
    }
}
