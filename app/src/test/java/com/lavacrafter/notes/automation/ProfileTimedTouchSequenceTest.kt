// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.os.SystemClock
import android.view.MotionEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
/** Exercises the exact Profile source helper without putting automation in Release. */
class ProfileTimedTouchSequenceTest {
    @Test
    fun producerCreatesCompleteChronologicalPanWhileFirstDeliveryIsBlocked() = runBlocking {
        withTimeout(5_000L) {
            val upCreated = CompletableDeferred<Unit>()
            val snapshots = mutableListOf<Sample>()
            val delivered = mutableListOf<Int>()
            val firstDeliveryFinished = AtomicBoolean(false)
            val down = SystemClock.uptimeMillis()

            deliverProfileTimedPan(
                steps = 6,
                durationMs = 120L,
                fromY = 10f,
                toY = 70f,
                fling = true,
                create = { action, y ->
                    val time = SystemClock.uptimeMillis()
                    snapshots += Sample(action, y, time)
                    MotionEvent.obtain(down, time, action, 5f, y, 0).also {
                        if (action == MotionEvent.ACTION_UP) {
                            assertFalse("source UP must precede first delivery completion", firstDeliveryFinished.get())
                            upCreated.complete(Unit)
                        }
                    }
                },
                consume = { event ->
                    if (delivered.isEmpty()) upCreated.await()
                    delivered += event.actionMasked
                    if (delivered.size == 1) firstDeliveryFinished.set(true)
                },
            )

            assertEquals(7, snapshots.size)
            assertEquals(6, snapshots.count { it.action == MotionEvent.ACTION_MOVE })
            assertEquals(MotionEvent.ACTION_UP, snapshots.last().action)
            assertEquals(7, delivered.size)
            assertEquals(snapshots.map { it.action }, delivered)
            assertTrue(firstDeliveryFinished.get())
            assertEquals(70f, snapshots.last().y, 0f)
            assertEquals(70f, snapshots.take(6).last().y, 0f)
            assertTrue(snapshots.zipWithNext().all { (a, b) -> b.time >= a.time })
            assertTrue(snapshots.take(6).zipWithNext().all { (a, b) -> b.y > a.y })
        }
    }

    @Test
    fun ordinaryPanKeepsQuietReleaseBeforeUp() = runBlocking {
        withTimeout(5_000L) {
            var lastMoveNanos = 0L
            var upNanos = 0L
            val down = SystemClock.uptimeMillis()
            deliverProfileTimedPan(
                steps = 1,
                durationMs = 1L,
                fromY = 0f,
                toY = 10f,
                fling = false,
                create = { action, y ->
                    if (action == MotionEvent.ACTION_MOVE) lastMoveNanos = System.nanoTime()
                    if (action == MotionEvent.ACTION_UP) upNanos = System.nanoTime()
                    val time = SystemClock.uptimeMillis()
                    MotionEvent.obtain(down, time, action, 0f, y, 0)
                },
                consume = {},
            )
            assertTrue("quiet release should be at least 120 ms", upNanos - lastMoveNanos >= 120_000_000L)
        }
    }

    private data class Sample(val action: Int, val y: Float, val time: Long)
}
