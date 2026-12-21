// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.engine

import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.state.InMemorySyncStateStore
import com.lavacrafter.notes.sync.state.SyncStateStore
import com.lavacrafter.notes.sync.wire.DoneBody
import com.lavacrafter.notes.sync.wire.FrameCodec
import com.lavacrafter.notes.sync.wire.IndexUpdateBody
import com.lavacrafter.notes.sync.wire.SyncProtocolException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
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
    private val committing = CommitTrackingStore(InMemorySyncStateStore(0xA1, 0xA2))
    private val a = Device("device-a", committing, clock)
    private val b = Device("device-b", 0xB1, 0xB2, clock)

    /**
     * Tracks what is committed: the local and peer sequences as of the end of the last outermost
     * transaction. Each commit takes a little while, so a frame sent before its commit would be seen.
     */
    private class CommitTrackingStore(private val inner: InMemorySyncStateStore) : SyncStateStore by inner {
        private var depth = 0
        @Volatile var committedLocalSequence = 0L
            private set
        @Volatile var committedPeerSequences: Map<String, Long> = emptyMap()
            private set
        @Volatile var commits = 0
            private set

        override fun <T> transaction(block: () -> T): T {
            if (depth > 0) return block()
            depth = 1
            try {
                val result = inner.transaction(block)
                Thread.sleep(2)
                committedLocalSequence = inner.localSequence
                committedPeerSequences = listOf("device-b").mapNotNull { id -> inner.peer(id)?.let { id to it.sequence } }.toMap()
                commits++
                return result
            } finally {
                depth = 0
            }
        }
    }

    /** Checks every frame as the writer hands it to the stream, against what was committed then. */
    private class CheckingOutput(private val target: OutputStream, private val store: CommitTrackingStore) : OutputStream() {
        private val pending = ByteArrayOutputStream()
        val violations = ArrayList<String>()
        var frames = 0

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            pending.write(b, off, len)
            check()
            target.write(b, off, len)
        }

        override fun flush() = target.flush()

        override fun close() = target.close()

        private fun check() {
            while (true) {
                val bytes = pending.toByteArray()
                val input = ByteArrayInputStream(bytes)
                val frame = try {
                    FrameCodec.read(input) ?: return
                } catch (_: SyncProtocolException) {
                    return // cut off: the rest comes with the next write
                }
                pending.reset()
                pending.write(bytes, bytes.size - input.available(), input.available())
                frames++
                val committedLocal = store.committedLocalSequence
                when (val body = frame.body) {
                    is IndexUpdateBody -> body.indexUpdate.records.maxOfOrNull { it.sequence }?.let {
                        if (it > committedLocal) violations += "entry $it sent with $committedLocal committed"
                    }
                    is DoneBody -> {
                        val done = body.done
                        val peer = store.committedPeerSequences["device-b"] ?: 0
                        if (done.localSequence > committedLocal || done.peerSequence > peer) {
                            violations += "$done sent with local $committedLocal, peer $peer committed"
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    private class Pipe {
        val input = PipedInputStream(64 * 1024)
        val output = PipedOutputStream(input)
    }

    private fun runBoth(config: SyncConfig = SyncConfig(), wrapOutputA: (OutputStream) -> OutputStream = { it }): Pair<SyncResult, SyncResult> {
        val aToB = Pipe()
        val bToA = Pipe()
        val pool = Executors.newFixedThreadPool(2)
        try {
            val ra = pool.submit(Callable { StreamSyncRunner(a.session(config), bToA.input, wrapOutputA(aToB.output), 10_000).run() })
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
    fun everyFrameLeavesOnlyAfterTheStateItReportsIsCommitted() {
        repeat(30) { i ->
            a.put(ObjectKey(OPAQUE_TYPE, "a$i"), "from a $i".toByteArray())
            b.put(ObjectKey(OPAQUE_TYPE, "b$i"), "from b $i".toByteArray())
        }
        a.editLines(ObjectKey(SET_TYPE, "shared")) { setOf("a") }
        b.editLines(ObjectKey(SET_TYPE, "shared")) { setOf("b") }
        var output: CheckingOutput? = null

        val (ra, rb) = runBoth(SyncConfig(maxRecordsPerUpdate = 4)) { stream -> CheckingOutput(stream, committing).also { output = it } }

        assertTrue("a: ${ra.failure}", ra.finished)
        assertTrue("b: ${rb.failure}", rb.finished)
        assertConverged(a, b)
        assertTrue("frames were checked", output!!.frames > 10)
        assertTrue("every session step is a transaction", committing.commits > 10)
        assertEquals(emptyList<String>(), output!!.violations)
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
