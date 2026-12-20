// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.engine

import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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

    @Test
    fun localChangesDoNotKeepASilentPeerAlive() {
        // The peer keeps the stream open and says nothing.
        val silent = Pipe()
        val runner = StreamSyncRunner(a.session(), silent.input, OutputStream.nullOutputStream(), 300)
        val accepted = ArrayList<ObjectKey>()
        val stop = AtomicBoolean(false)
        val editor = Thread {
            var i = 0
            // At most 5 s of edits, so that a runner that never times out fails the test instead of hanging.
            while (!stop.get() && i < 100) {
                val content = "edit $i".toByteArray()
                val key = ObjectKey(OPAQUE_TYPE, "k${i++}")
                if (!runner.notifyLocalChange(key, ContentHash.of(content), content.size.toLong())) break
                synchronized(accepted) { accepted += key }
                Thread.sleep(50)
            }
        }
        editor.start()

        val started = System.nanoTime()
        val result = runner.run()
        val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        stop.set(true)
        editor.join(5_000)
        silent.output.close()

        assertFalse(result.finished)
        assertTrue("ended after $elapsedMillis ms", elapsedMillis < 3_000)
        // Every change the runner accepted is in the index, so the next session sends it.
        assertTrue(accepted.isNotEmpty())
        for (key in synchronized(accepted) { accepted.toList() }) assertNotNull("$key recorded", a.state.localRecord(key))
        assertTrue(result.hasUnsentChanges)
    }

    @Test
    fun localChangeIsRefusedOnceTheRunEnded() {
        val toA = Pipe()
        toA.output.close()
        val runner = StreamSyncRunner(a.session(), toA.input, OutputStream.nullOutputStream(), 5_000)
        runner.run()

        assertFalse(runner.notifyLocalChange(ObjectKey(OPAQUE_TYPE, "1"), null, 0))
    }
}
