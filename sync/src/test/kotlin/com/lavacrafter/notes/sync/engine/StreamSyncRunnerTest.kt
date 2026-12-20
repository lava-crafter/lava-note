// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.engine

import com.lavacrafter.notes.sync.model.ObjectKey
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The session over real byte streams, on real threads. */
class StreamSyncRunnerTest {
    private val clock = TestClock()
    private val a = Device("device-a", 0xA1, 0xA2, clock)
    private val b = Device("device-b", 0xB1, 0xB2, clock)

    private class Pipe {
        val input = PipedInputStream(64 * 1024)
        val output = PipedOutputStream(input)
    }

    private fun runBoth(config: SyncConfig = SyncConfig()): Pair<SyncResult, SyncResult> {
        val aToB = Pipe()
        val bToA = Pipe()
        val pool = Executors.newFixedThreadPool(2)
        try {
            val ra = pool.submit(Callable { StreamSyncRunner(a.session(config), bToA.input, aToB.output, 10_000).run() })
            val rb = pool.submit(Callable { StreamSyncRunner(b.session(config), aToB.input, bToA.output, 10_000).run() })
            return ra.get(30, TimeUnit.SECONDS) to rb.get(30, TimeUnit.SECONDS)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun bothSidesSendLargeObjectsAtOnceWithoutDeadlock() {
        // Each side holds more than the pipe buffer of data the other needs.
        repeat(8) { i ->
            a.put(ObjectKey(OPAQUE_TYPE, "a$i"), ByteArray(200_000) { (it + i).toByte() })
            b.put(ObjectKey(OPAQUE_TYPE, "b$i"), ByteArray(200_000) { (it * i).toByte() })
        }
        a.editLines(ObjectKey(SET_TYPE, "shared")) { setOf("a") }
        b.editLines(ObjectKey(SET_TYPE, "shared")) { setOf("b") }

        val (ra, rb) = runBoth(SyncConfig(chunkBytes = 50_000))

        assertTrue("a: ${ra.failure}", ra.finished)
        assertTrue("b: ${rb.failure}", rb.finished)
        assertConverged(a, b)
        assertEquals(setOf("a", "b"), a.lines(ObjectKey(SET_TYPE, "shared")))
    }

    @Test
    fun streamEndingEarlyFailsTheSession() {
        a.editLines(ObjectKey(SET_TYPE, "1")) { setOf("x") }
        val toA = Pipe()
        // The "peer" says nothing and hangs up.
        toA.output.close()

        val result = StreamSyncRunner(a.session(), toA.input, OutputStream.nullOutputStream(), 5_000).run()

        assertFalse(result.finished)
        assertNotNull(result.failure)
    }

    @Test
    fun garbageOnTheStreamFailsTheSession() {
        val garbage: InputStream = byteArrayOf(3, 1, 2, 3).inputStream()

        val result = StreamSyncRunner(a.session(), garbage, OutputStream.nullOutputStream(), 5_000).run()

        assertFalse(result.finished)
        assertTrue(result.failure!!.isNotEmpty())
    }
}
