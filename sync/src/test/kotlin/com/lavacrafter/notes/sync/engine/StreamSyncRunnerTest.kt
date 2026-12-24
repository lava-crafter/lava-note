// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.engine

import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.model.ObjectRecord
import com.lavacrafter.notes.sync.state.InMemorySyncStateStore
import com.lavacrafter.notes.sync.state.SyncStateStore
import com.lavacrafter.notes.sync.wire.Done
import com.lavacrafter.notes.sync.wire.DoneBody
import com.lavacrafter.notes.sync.wire.FrameCodec
import com.lavacrafter.notes.sync.wire.IndexUpdateBody
import com.lavacrafter.notes.sync.wire.SyncProtocolException
import com.lavacrafter.notes.sync.wire.WireFrame
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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

    /** [stream] with its output replaced. */
    private class WithOutput(private val stream: SyncStream, override val output: OutputStream) : SyncStream by stream

    private fun runBoth(config: SyncConfig = SyncConfig(), configB: SyncConfig = config, wrapOutputA: (OutputStream) -> OutputStream = { it }): Pair<SyncResult, SyncResult> {
        val (streamA, streamB) = SocketSyncStream.pair()
        val pool = Executors.newFixedThreadPool(2)
        try {
            val ra = pool.submit(
                Callable { StreamSyncRunner(a.session(config), WithOutput(streamA, wrapOutputA(streamA.output)), 10_000).run() },
            )
            val rb = pool.submit(Callable { StreamSyncRunner(b.session(configB), streamB, 10_000).run() })
            return ra.get(30, TimeUnit.SECONDS) to rb.get(30, TimeUnit.SECONDS)
        } finally {
            pool.shutdownNow()
            assertFalse(streamA.isOpen)
            assertFalse(streamB.isOpen)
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
        val (stream, peer) = SocketSyncStream.pair()
        // The "peer" says nothing and hangs up.
        peer.close()

        val result = StreamSyncRunner(a.session(), stream, 5_000).run()

        assertFalse(result.finished)
        assertNotNull(result.failure)
    }

    @Test
    fun garbageOnTheStreamFailsTheSession() {
        val (stream, peer) = SocketSyncStream.pair()
        peer.output.write(byteArrayOf(3, 1, 2, 3))
        peer.finishOutput()

        val result = StreamSyncRunner(a.session(), stream, 5_000).run()

        assertFalse(result.finished)
        assertTrue(result.failure!!.isNotEmpty())
    }

    @Test
    fun localChangesDoNotKeepASilentPeerAlive() {
        // The peer keeps the stream open and says nothing.
        val (stream, silent) = SocketSyncStream.pair()
        val runner = StreamSyncRunner(a.session(), stream, 300)
        val accepted = ArrayList<ObjectKey>()
        val stop = AtomicBoolean(false)
        val editor = Thread {
            var i = 0
            // At most 5 s of edits, so that a runner that never times out fails the test instead of hanging.
            while (!stop.get() && i < 100) {
                val content = "edit $i".toByteArray()
                val key = ObjectKey(OPAQUE_TYPE, "k${i++}")
                if (!runner.notifyLocalChange(key, ContentHash.of(content), content.size.toLong(), clock())) break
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
        silent.close()

        assertFalse(result.finished)
        assertTrue("ended after $elapsedMillis ms", elapsedMillis < 3_000)
        // Every change the runner accepted is in the index, so the next session sends it.
        assertTrue(accepted.isNotEmpty())
        for (key in synchronized(accepted) { accepted.toList() }) assertNotNull("$key recorded", a.state.localRecord(key))
        assertTrue(result.hasUnsentChanges)
    }

    @Test
    fun timeThisSideTakesDoesNotCountAsSilenceOfThePeer() {
        repeat(3) { b.put(ObjectKey(OPAQUE_TYPE, "$it"), byteArrayOf(it.toByte())) }
        a.repository.beforeWrite = { Thread.sleep(600) }
        val (streamA, streamB) = SocketSyncStream.pair()
        val pool = Executors.newFixedThreadPool(2)
        try {
            val ra = pool.submit(Callable { StreamSyncRunner(a.session(), streamA, 400).run() })
            val rb = pool.submit(Callable { StreamSyncRunner(b.session(), streamB, 10_000).run() })
            assertNull(ra.get(30, TimeUnit.SECONDS).failure)
            assertTrue(rb.get(30, TimeUnit.SECONDS).finished)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun localChangeIsRefusedOnceTheRunEnded() {
        val (stream, peer) = SocketSyncStream.pair()
        peer.close()
        val runner = StreamSyncRunner(a.session(), stream, 5_000)
        runner.run()

        assertFalse(runner.notifyLocalChange(ObjectKey(OPAQUE_TYPE, "1"), null, 0, clock()))
    }

    /**
     * Plays the peer of a session by hand: finishes it, then keeps sending [late] frames before it
     * reads what is left. Returns what the runner made of it and the bytes read after the last one.
     */
    private fun finishWithLateFrames(late: Int): Pair<SyncResult, Int> {
        val (stream, peer) = SocketSyncStream.pair()
        val pool = Executors.newSingleThreadExecutor()
        try {
            val result = pool.submit(Callable { StreamSyncRunner(a.session(), stream, 5_000).run() })
            val session = b.session()
            val frames = ArrayDeque(session.start())
            while (true) {
                while (frames.isNotEmpty()) peer.output.write(FrameCodec.encode(frames.removeFirst()))
                if (!session.isActive) break
                frames += session.receive(FrameCodec.read(peer.input)!!)
            }
            // Unread bytes in the runner's socket when it closes would reset the peer's end.
            repeat(late) {
                peer.output.write(FrameCodec.encode(WireFrame(DoneBody(Done(localSequence = 0, peerSequence = 0)))))
                Thread.sleep(20)
            }
            peer.finishOutput()
            val rest = peer.input.readAllBytes().size
            return result.get(10, TimeUnit.SECONDS) to rest
        } finally {
            pool.shutdownNow()
            peer.close()
        }
    }

    @Test
    fun aFinishedSessionEndsWithACleanEndOfStreamEvenWhenFramesStillArrive() {
        a.put(ObjectKey(OPAQUE_TYPE, "1"), "x".toByteArray())

        val (result, _) = finishWithLateFrames(late = 10)

        assertTrue("${result.failure}", result.finished)
        assertFalse(result.hasUnsentChanges)
    }

    @Test
    fun aPeerThatNeverClosesHoldsAFinishedSessionOnlyBriefly() {
        val (stream, peer) = SocketSyncStream.pair()
        val pool = Executors.newSingleThreadExecutor()
        try {
            val result = pool.submit(Callable { StreamSyncRunner(a.session(), stream, 30_000, closeTimeoutMillis = 300).run() })
            val session = b.session()
            val frames = ArrayDeque(session.start())
            while (true) {
                while (frames.isNotEmpty()) peer.output.write(FrameCodec.encode(frames.removeFirst()))
                if (!session.isActive) break
                frames += session.receive(FrameCodec.read(peer.input)!!)
            }

            assertTrue(result.get(5, TimeUnit.SECONDS).finished)
            assertFalse(stream.isOpen)
        } finally {
            pool.shutdownNow()
            peer.close()
        }
    }

    @Test
    fun aStoreErrorWhileRecordingLeftoverChangesStillEndsTheStreamAndItsThreads() {
        val before = syncThreads()
        val store = FailingStore(InMemorySyncStateStore(0xA1, 0xA2))
        val device = Device("device-a", store, clock)
        val (stream, peer) = SocketSyncStream.pair()
        val runner = StreamSyncRunner(device.session(), stream, 5_000)
        // The session fails on its first step; the change is still queued when the run winds up.
        runner.notifyLocalChange(ObjectKey(OPAQUE_TYPE, "1"), ContentHash.of(byteArrayOf(1)), 1, clock())
        store.failing = true

        assertThrows(IllegalStateException::class.java) { runner.run() }

        assertFalse(stream.isOpen)
        // Returns only because the stream ended.
        runCatching { peer.input.readAllBytes() }
        peer.close()
        assertEquals(before, syncThreads())
    }

    @Test
    fun anObjectTooLargeForOneSideIsLeftOutAndTheRestSyncs() {
        val large = ObjectKey(OPAQUE_TYPE, "large")
        a.put(large, ByteArray(5_000))
        a.put(ObjectKey(OPAQUE_TYPE, "small"), ByteArray(50))
        b.put(ObjectKey(OPAQUE_TYPE, "large too"), ByteArray(5_000))
        val (resultA, resultB) = runBoth(SyncConfig(maxObjectBytes = 1_000), configB = SyncConfig())
        assertTrue(resultA.finished && resultB.finished)
        assertEquals(0, a.repository.objects.keys.count { it.id == "large too" })
        assertEquals(setOf("small", "large too"), b.repository.objects.keys.map { it.id }.toSet())
    }

    @Test
    fun aConflictOnAnObjectTooLargeHereFetchesNothing() {
        val key = ObjectKey(OPAQUE_TYPE, "x")
        a.put(key, ByteArray(5_000))
        b.put(key, ByteArray(500))
        val (resultA, resultB) = runBoth(SyncConfig(maxObjectBytes = 1_000), configB = SyncConfig())
        assertTrue(resultA.finished && resultB.finished)
        assertEquals(0, resultA.stats.objectsFetched)
        assertEquals(setOf(key), resultA.deferredKeys)
    }

    @Test
    fun anAgreedObjectTooLargeToKeepLeavesNoOlderAncestor() {
        val key = ObjectKey(OPAQUE_TYPE, "x")
        a.put(key, ByteArray(500))
        runBoth()
        assertNotNull(a.state.ancestor("device-b", key))
        for (device in listOf(a, b)) device.put(key, ByteArray(5_000))
        runBoth(SyncConfig(maxObjectBytes = 1_000))
        assertEquals(null, a.state.ancestor("device-b", key))
        assertEquals(null, b.state.ancestor("device-a", key))
    }

    /** On Android an exception that leaves a thread ends the app. */
    private fun runWithoutUncaughtExceptions(stream: SyncStream): SyncResult {
        val uncaught = java.util.Collections.synchronizedList(ArrayList<Throwable>())
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
        try {
            return StreamSyncRunner(a.session(), stream, idleTimeoutMillis = 500, closeTimeoutMillis = 5_000).run()
                .also { assertEquals(emptyList<Throwable>(), uncaught) }
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
    }

    @Test
    fun aWriterInterruptedWhileItsStreamFailsEndsQuietly() {
        val (stream, peer) = SocketSyncStream.pair()
        val output = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                try {
                    Thread.sleep(20_000)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("interrupted")
                }
            }
        }
        assertFalse(runWithoutUncaughtExceptions(WithOutput(stream, output)).finished)
        peer.close()
    }

    @Test
    fun aReaderWithoutMemoryFailsOnlyTheSession() {
        val (stream, peer) = SocketSyncStream.pair()
        val input = object : java.io.InputStream() {
            var thrown = false
            override fun read(): Int = -1
            override fun read(b: ByteArray, off: Int, len: Int): Int = if (thrown) -1 else { thrown = true; throw OutOfMemoryError("test") }
        }
        val result = runWithoutUncaughtExceptions(object : SyncStream by stream { override val input = input })
        assertFalse(result.finished)
        assertTrue(result.failure, "memory" in result.failure!!)
        peer.close()
    }

    @Test
    fun abortingTheStreamFromAnotherThreadEndsTheRun() {
        val before = syncThreads()
        // More than the socket buffers hold, to a peer that does not read: the writer blocks too.
        val (stream, peer) = SocketSyncStream.pair()
        val pool = Executors.newSingleThreadExecutor()
        try {
            repeat(4_000) { a.put(ObjectKey(OPAQUE_TYPE, "k$it"), "content $it".toByteArray()) }
            peer.output.write(FrameCodec.encode(b.session().start().first()))
            val result = pool.submit(Callable { StreamSyncRunner(a.session(), stream, 30_000).run() })
            Thread.sleep(500)

            stream.abort()

            assertFalse(result.get(3, TimeUnit.SECONDS).finished)
            assertFalse(stream.isOpen)
            assertEquals(before, syncThreads())
        } finally {
            pool.shutdownNow()
            peer.close()
        }
    }

    private fun syncThreads(): Int = Thread.getAllStackTraces().keys.count { it.isAlive && it.name in setOf("sync-reader", "sync-writer") }

    private class FailingStore(private val inner: SyncStateStore) : SyncStateStore by inner {
        var failing = false

        override fun <T> transaction(block: () -> T): T {
            check(!failing) { "disk full" }
            return inner.transaction(block)
        }

        override fun putLocalRecord(record: ObjectRecord) {
            check(!failing) { "disk full" }
            inner.putLocalRecord(record)
        }
    }
}
