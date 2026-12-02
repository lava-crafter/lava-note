// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.history

import com.lavacrafter.notes.ink.HistoryInvalidationScope
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryRedrawSchedulerTest {
    @Test
    fun requestRedrawCoalescesMultipleCallsIntoOneCallback() {
        val dispatcher = TestHistoryRedrawCallbackDispatcher()
        val redrawReasons = mutableListOf<String>()
        val scheduler = testScheduler(dispatcher, redrawReasons)

        scheduler.requestRedraw("first")
        scheduler.requestRedraw("second")

        dispatcher.advanceTimeBy(15L)
        assertEquals(emptyList<String>(), redrawReasons)

        dispatcher.advanceTimeBy(1L)
        assertEquals(listOf("second"), redrawReasons)
    }

    @Test
    fun requestRedrawAfterInputIdleDoesNotRedrawWithinIdleWindowWhileInputActive() {
        val dispatcher = TestHistoryRedrawCallbackDispatcher()
        val redrawReasons = mutableListOf<String>()
        val scheduler = testScheduler(dispatcher, redrawReasons)

        scheduler.onRealtimeInputStarted()
        scheduler.requestRedrawAfterInputIdle("stroke-committed")

        dispatcher.advanceTimeBy(64L)

        assertEquals(emptyList<String>(), redrawReasons)
    }

    @Test
    fun requestRedrawAfterInputIdleRedrawsOnceAfterInputEnds() {
        val dispatcher = TestHistoryRedrawCallbackDispatcher()
        val redrawReasons = mutableListOf<String>()
        val scheduler = testScheduler(dispatcher, redrawReasons)

        scheduler.onRealtimeInputStarted()
        scheduler.requestRedrawAfterInputIdle("stroke-committed")
        dispatcher.advanceTimeBy(50L)

        scheduler.onRealtimeInputEnded()
        dispatcher.advanceTimeBy(63L)
        assertEquals(emptyList<String>(), redrawReasons)

        dispatcher.advanceTimeBy(1L)
        assertEquals(listOf("stroke-committed"), redrawReasons)
    }

    @Test
    fun multipleStrokeCommitsDuringActiveInputProduceOneCatchUpRedraw() {
        val dispatcher = TestHistoryRedrawCallbackDispatcher()
        val redrawReasons = mutableListOf<String>()
        val scheduler = testScheduler(dispatcher, redrawReasons)

        scheduler.onRealtimeInputStarted()
        scheduler.requestRedrawAfterInputIdle("stroke-1")
        dispatcher.advanceTimeBy(10L)
        scheduler.requestRedrawAfterInputIdle("stroke-2")
        dispatcher.advanceTimeBy(10L)
        scheduler.requestRedrawAfterInputIdle("stroke-3")

        scheduler.onRealtimeInputEnded()
        dispatcher.advanceTimeBy(64L)

        assertEquals(listOf("stroke-3"), redrawReasons)
    }

    @Test
    fun flushNowCancelsDelayedCallbacksAndRunsImmediately() {
        val dispatcher = TestHistoryRedrawCallbackDispatcher()
        val redrawReasons = mutableListOf<String>()
        val scheduler = testScheduler(dispatcher, redrawReasons)

        scheduler.requestRedraw("normal")
        scheduler.requestRedrawAfterInputIdle("idle")

        scheduler.flushNow("undo")
        assertEquals(listOf("undo"), redrawReasons)

        dispatcher.advanceTimeBy(500L)
        assertEquals(listOf("undo"), redrawReasons)
    }

    @Test
    fun onRealtimeInputStartedCancelsPendingIdleCatchUpButPreservesPendingReason() {
        val dispatcher = TestHistoryRedrawCallbackDispatcher()
        val redrawReasons = mutableListOf<String>()
        val scheduler = testScheduler(dispatcher, redrawReasons)

        scheduler.requestRedrawAfterInputIdle("stroke-committed")
        dispatcher.advanceTimeBy(32L)

        scheduler.onRealtimeInputStarted()
        dispatcher.advanceTimeBy(100L)
        assertEquals(emptyList<String>(), redrawReasons)

        scheduler.onRealtimeInputEnded()
        dispatcher.advanceTimeBy(59L)
        assertEquals(emptyList<String>(), redrawReasons)

        dispatcher.advanceTimeBy(1L)
        assertEquals(listOf("stroke-committed"), redrawReasons)
    }

    @Test
    fun requestRedrawAfterInputIdleUsesMaxDelayCatchUpDuringContinuousInput() {
        val dispatcher = TestHistoryRedrawCallbackDispatcher()
        val redrawReasons = mutableListOf<String>()
        val scheduler = testScheduler(dispatcher, redrawReasons)

        scheduler.onRealtimeInputStarted()
        scheduler.requestRedrawAfterInputIdle("stroke-committed")

        dispatcher.advanceTimeBy(191L)
        assertEquals(emptyList<String>(), redrawReasons)

        dispatcher.advanceTimeBy(1L)
        assertEquals(listOf("stroke-committed"), redrawReasons)
    }

    @Test
    fun normalRedrawDuringActiveInputDefersUntilInputEnds() {
        val dispatcher = TestHistoryRedrawCallbackDispatcher()
        val redrawReasons = mutableListOf<String>()
        val scheduler = testScheduler(dispatcher, redrawReasons)

        scheduler.onRealtimeInputStarted()
        scheduler.requestRedrawAfterInputIdle("stroke-committed")
        dispatcher.advanceTimeBy(10L)
        scheduler.requestRedraw("viewport-change")

        dispatcher.advanceTimeBy(16L)
        assertEquals(emptyList<String>(), redrawReasons)

        dispatcher.advanceTimeBy(100L)
        assertEquals(emptyList<String>(), redrawReasons)

        scheduler.onRealtimeInputEnded()
        dispatcher.advanceTimeBy(64L)
        assertEquals(listOf("stroke-committed"), redrawReasons)
    }

    @Test
    fun normalRedrawDuringActiveInputUsesMaxDelayCatchUp() {
        val dispatcher = TestHistoryRedrawCallbackDispatcher()
        val redrawReasons = mutableListOf<String>()
        val scheduler = testScheduler(dispatcher, redrawReasons)

        scheduler.onRealtimeInputStarted()
        scheduler.requestRedraw("viewport-change")

        dispatcher.advanceTimeBy(191L)
        assertEquals(emptyList<String>(), redrawReasons)

        dispatcher.advanceTimeBy(1L)
        assertEquals(listOf("viewport-change"), redrawReasons)
    }

    @Test
    fun flushNowDuringActiveInputRunsImmediately() {
        val dispatcher = TestHistoryRedrawCallbackDispatcher()
        val redrawReasons = mutableListOf<String>()
        val scheduler = testScheduler(dispatcher, redrawReasons)

        scheduler.onRealtimeInputStarted()
        scheduler.requestRedraw("viewport-change")

        scheduler.flushNow("undo")
        assertEquals(listOf("undo"), redrawReasons)

        dispatcher.advanceTimeBy(500L)
        assertEquals(listOf("undo"), redrawReasons)
    }

    @Test
    fun flushNowPreservesPendingInvalidationScope() {
        val dispatcher = TestHistoryRedrawCallbackDispatcher()
        val redrawScopes = mutableListOf<HistoryInvalidationScope>()
        val scheduler = CoalescingHistoryRedrawScheduler(
            onScheduledRedraw = { _, scope -> redrawScopes += scope },
            onImmediateRedraw = { _, scope -> redrawScopes += scope },
            normalCoalesceDelayMs = 16L,
            inputIdleDelayMs = 64L,
            maxIdleDelayMs = 192L,
            callbackDispatcher = dispatcher,
            clock = { dispatcher.currentTimeMs },
        )

        scheduler.requestRedraw(
            reason = "stroke-committed",
            invalidationScope = HistoryInvalidationScope.Full,
        )
        scheduler.flushNow(
            reason = "viewport",
            invalidationScope = HistoryInvalidationScope.None,
        )

        assertEquals(listOf(HistoryInvalidationScope.Full), redrawScopes)
    }

    @Test
    fun normalRedrawWhileInputIdleConsumesPendingIdleRedraw() {
        val dispatcher = TestHistoryRedrawCallbackDispatcher()
        val redrawReasons = mutableListOf<String>()
        val scheduler = testScheduler(dispatcher, redrawReasons)

        scheduler.requestRedrawAfterInputIdle("stroke-committed")
        dispatcher.advanceTimeBy(10L)
        scheduler.requestRedraw("viewport-change")

        dispatcher.advanceTimeBy(16L)
        assertEquals(listOf("viewport-change"), redrawReasons)

        dispatcher.advanceTimeBy(100L)
        assertEquals(listOf("viewport-change"), redrawReasons)
    }

    private fun testScheduler(
        dispatcher: TestHistoryRedrawCallbackDispatcher,
        redrawReasons: MutableList<String>,
    ): CoalescingHistoryRedrawScheduler {
        return CoalescingHistoryRedrawScheduler(
            onScheduledRedraw = { reason -> redrawReasons += reason },
            onImmediateRedraw = { reason -> redrawReasons += reason },
            normalCoalesceDelayMs = 16L,
            inputIdleDelayMs = 64L,
            maxIdleDelayMs = 192L,
            callbackDispatcher = dispatcher,
            clock = { dispatcher.currentTimeMs },
        )
    }

    private class TestHistoryRedrawCallbackDispatcher : HistoryRedrawCallbackDispatcher {
        private data class ScheduledTask(
            val runnable: Runnable,
            val dueAtMs: Long,
            val sequenceNumber: Long,
        )

        var currentTimeMs: Long = 0L
            private set

        private var nextSequenceNumber: Long = 0L
        private val tasks = mutableListOf<ScheduledTask>()

        override fun postDelayed(runnable: Runnable, delayMs: Long) {
            tasks += ScheduledTask(
                runnable = runnable,
                dueAtMs = currentTimeMs + delayMs.coerceAtLeast(0L),
                sequenceNumber = nextSequenceNumber++,
            )
        }

        override fun removeCallbacks(runnable: Runnable) {
            tasks.removeAll { task -> task.runnable === runnable }
        }

        fun advanceTimeBy(deltaMs: Long) {
            currentTimeMs += deltaMs
            runDueTasks()
        }

        private fun runDueTasks() {
            while (true) {
                val nextTask = tasks
                    .filter { task -> task.dueAtMs <= currentTimeMs }
                    .minWithOrNull(compareBy<ScheduledTask>({ it.dueAtMs }, { it.sequenceNumber }))
                    ?: return
                tasks.remove(nextTask)
                nextTask.runnable.run()
            }
        }
    }
}
