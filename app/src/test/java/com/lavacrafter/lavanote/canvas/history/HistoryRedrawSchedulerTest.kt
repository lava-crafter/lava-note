package com.lavacrafter.notes.canvas.history

import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryRedrawSchedulerTest {
    @Test
    fun immediateSchedulerForwardsAllRedrawRequests() {
        var redrawCount = 0
        val scheduler = ImmediateHistoryRedrawScheduler { redrawCount += 1 }

        scheduler.requestRedraw("commit")
        scheduler.requestRedrawAfterInputIdle("idle")
        scheduler.flushNow("flush")

        assertEquals(3, redrawCount)
    }

    @Test
    fun immediateSchedulerRealtimeCallbacksAreNoOps() {
        var redrawCount = 0
        val scheduler = ImmediateHistoryRedrawScheduler { redrawCount += 1 }

        scheduler.onRealtimeInputStarted()
        scheduler.onRealtimeInputEnded()

        assertEquals(0, redrawCount)
    }
}
