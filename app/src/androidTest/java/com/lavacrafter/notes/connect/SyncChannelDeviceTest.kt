// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.connect

import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.util.Log
import com.lavacrafter.notes.sync.engine.Device
import com.lavacrafter.notes.sync.engine.SET_TYPE
import com.lavacrafter.notes.sync.engine.StreamSyncRunner
import com.lavacrafter.notes.sync.engine.SyncResult
import com.lavacrafter.notes.sync.engine.TestClock
import com.lavacrafter.notes.sync.engine.assertConverged
import com.lavacrafter.notes.sync.engine.encodeSet
import com.lavacrafter.notes.sync.model.ObjectKey
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sessions over the descriptors Android really hands out: a socket pair, passed through a Parcel as
 * Lava Connect does. Host tests cannot show how these behave when they are shut down and closed.
 *
 *   ./gradlew deviceAcceptance -Psuite=com.lavacrafter.notes.connect.SyncChannelDeviceTest
 */
class SyncChannelDeviceTest {
    private val threads = Executors.newCachedThreadPool()

    @After fun tearDown() {
        threads.shutdownNow()
    }

    private fun pair(): Pair<SyncChannel, SyncChannel> {
        val (one, two) = ParcelFileDescriptor.createSocketPair()
        return SyncChannel(one.throughParcel()) to SyncChannel(two.throughParcel())
    }

    private fun ParcelFileDescriptor.throughParcel(): ParcelFileDescriptor {
        val parcel = Parcel.obtain()
        try {
            parcel.writeFileDescriptor(fileDescriptor)
            parcel.setDataPosition(0)
            return parcel.readFileDescriptor()
        } finally {
            parcel.recycle()
            close()
        }
    }

    private fun <T> start(block: () -> T) = threads.submit(Callable(block))

    private fun sync(a: Device, b: Device): Pair<SyncResult, SyncResult> {
        val (streamA, streamB) = pair()
        val resultB = start { StreamSyncRunner(b.session(), streamB).run() }
        val resultA = StreamSyncRunner(a.session(), streamA).run()
        return resultA to resultB.get(30, TimeUnit.SECONDS)
    }

    @Test fun sessionsEndCleanlyAndLeaveNoDescriptors() {
        val clock = TestClock()
        val a = Device("a", 1, 11, clock)
        val b = Device("b", 2, 22, clock)
        // Larger than the buffers of a socket, so that both sides block on writing.
        a.put(ObjectKey(SET_TYPE, "large"), encodeSet((0 until 60_000).map { "line $it" }.toSet()))
        b.put(ObjectKey(SET_TYPE, "other"), encodeSet((0 until 60_000).map { "other $it" }.toSet()))
        fun session(round: Int) {
            a.put(ObjectKey(SET_TYPE, "round"), encodeSet(setOf("$round")))
            for (result in sync(a, b).toList()) assertTrue("round $round: ${result.failure}", result.finished)
        }
        // Classes, threads and streams of the first rounds stay.
        repeat(5) { session(it) }
        val before = openDescriptors()
        val startedAt = System.nanoTime()
        repeat(100) { session(5 + it) }
        val after = openDescriptors()
        Log.i("SyncChannelDeviceTest", "100 sessions in ${(System.nanoTime() - startedAt) / 1_000_000} ms, descriptors $before -> $after")
        assertConverged(a, b)
        assertTrue("descriptors: $before before, $after after", after <= before + 5)
    }

    @Test fun theOutputEndsWhileTheInputStaysOpen() {
        val (one, two) = pair()
        one.output.write(byteArrayOf(1, 2, 3))
        one.finishOutput()
        assertEquals(listOf(1, 2, 3, -1), List(4) { two.input.read() })
        two.output.write(4)
        two.finishOutput()
        assertEquals(listOf(4, -1), List(2) { one.input.read() })
        one.close()
        two.close()
    }

    @Test fun abortWakesABlockedReaderAndWriter() {
        val (one, two) = pair()
        val reader = start { runCatching { one.input.read() }.getOrDefault(-1) }
        val writer = start { runCatching { while (true) one.output.write(ByteArray(64 * 1024)) }.isFailure }
        Thread.sleep(300)
        assertTrue("both block", !reader.isDone && !writer.isDone)
        one.abort()
        assertEquals(-1, reader.get(5, TimeUnit.SECONDS))
        assertTrue(writer.get(5, TimeUnit.SECONDS))
        one.close()
        // Nothing left to reach.
        one.abort()
        one.close()
        two.close()
    }

    private fun openDescriptors(): Int = File("/proc/self/fd").list()!!.size
}
