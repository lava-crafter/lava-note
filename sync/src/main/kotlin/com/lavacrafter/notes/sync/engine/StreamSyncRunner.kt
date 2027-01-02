// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.engine

import com.lavacrafter.notes.sync.asset.AssetRef
import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.wire.FrameCodec
import com.lavacrafter.notes.sync.wire.SyncProtocolException
import com.lavacrafter.notes.sync.wire.WireFrame
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** How a session over a stream ended. */
data class SyncResult(
    val finished: Boolean,
    val failure: String?,
    val deferredKeys: Set<ObjectKey>,
    /** The peer has not confirmed everything this side has ([SyncSession.hasUnsentChanges]); run another session. */
    val hasUnsentChanges: Boolean,
    /** Files the notes here refer to and still lack ([SyncSession.missingAssets]). */
    val missingAssets: Set<AssetRef>,
    /** Some of them for want of space on the disk. */
    val outOfSpace: Boolean,
    val stats: SyncStats,
)

/**
 * Runs one [SyncSession] over a byte stream (on Android, the file descriptor the transport hands
 * over). One thread reads frames, one writes them, and the session itself runs on the thread that
 * calls [run], so the repository and state store are only ever touched from there. Writing on its
 * own thread means both sides can send large replies at the same time without deadlocking on full
 * stream buffers. Every session step stores its state changes before it hands over the frames it
 * produced (see [SyncSession]), so a frame reaches the writer only after the state it reports.
 *
 * While [run] runs, report local changes through [notifyLocalChange], which records them on the
 * session's thread; record them in the [SyncIndex] directly only when no session is running.
 *
 * [run] always closes the stream and the session before it returns, also when it throws: an exception from the
 * repository or the state store ends it with that exception. When the session itself came to an end
 * (it finished, or either side sent `Close`), the runner first ends its output and reads to the end
 * of the peer's. Closing a socket with unread bytes in it resets the connection, and the peer could
 * then lose the last frames, `Done` among them. In every other case it aborts the stream.
 */
class StreamSyncRunner(
    private val session: SyncSession,
    private val stream: SyncStream,
    /** Fails the session when the peer sends nothing for this long. */
    private val idleTimeoutMillis: Long = 60_000,
    /** How long a session that ended waits for its last frames to leave and for the peer's end of the stream. */
    private val closeTimeoutMillis: Long = 5_000,
) {
    private sealed interface Event {
        class Frame(val frame: WireFrame) : Event
        class LocalChange(val key: ObjectKey, val hash: ContentHash?, val size: Long, val atMillis: Long) : Event
        class InputEnded(val error: IOException?) : Event
        class OutputFailed(val error: IOException) : Event
    }

    private val events = LinkedBlockingQueue<Event>()
    private val outgoing = LinkedBlockingQueue<Any>()
    private val endOfOutput = Any()

    private val acceptLock = Any()
    private var accepting = true

    /** Set once the session is over: frames that still arrive are read and dropped. */
    @Volatile private var winding = false

    /**
     * Records that the app changed [key] to content with [hash] and [size] (null hash: deleted), on
     * the session's thread, and lets the session send it. [atMillis] is when the change was made: the
     * session may get to it much later. Safe from any thread. Changes reported
     * before [run] returns are recorded before it returns. Returns false once [run] has ended: record
     * the change with [SyncIndex.recordLocalHash] then.
     */
    fun notifyLocalChange(key: ObjectKey, hash: ContentHash?, size: Long, atMillis: Long): Boolean = synchronized(acceptLock) {
        if (accepting) events.add(Event.LocalChange(key, hash, size, atMillis))
        accepting
    }

    fun run(): SyncResult {
        val reader = Thread({ readLoop() }, "sync-reader").apply { isDaemon = true }
        val writer = Thread({ writeLoop() }, "sync-writer").apply { isDaemon = true }
        reader.start()
        writer.start()
        // Whether the session ended by itself, on a stream that still works.
        var ended = false
        try {
            send(session.start())
            // Only frames from the peer count as a sign of life; local changes do not. The time this side
            // takes itself does not count: the peer may be waiting for it.
            var deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(idleTimeoutMillis)
            while (session.isActive) {
                val event = events.poll((deadline - System.nanoTime()).coerceAtLeast(0), TimeUnit.NANOSECONDS)
                val began = System.nanoTime()
                when (event) {
                    null -> session.streamClosed("no frame from the peer for $idleTimeoutMillis ms")
                    is Event.Frame -> {
                        send(session.receive(event.frame))
                        deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(idleTimeoutMillis)
                    }
                    is Event.LocalChange -> {
                        send(session.recordLocalChange(event.key, event.hash, event.size, event.atMillis))
                        deadline += System.nanoTime() - began
                    }
                    is Event.InputEnded -> session.streamClosed(
                        event.error?.let { "stream failed: ${it.message}" } ?: "peer closed the stream",
                    )
                    is Event.OutputFailed -> session.streamClosed("writing failed: ${event.error.message}")
                }
                ended = !session.isActive && (event is Event.Frame || event is Event.LocalChange)
            }
        } catch (e: SyncProtocolException) {
            // Only encoding throws this here: a frame this side built is too large to send.
            session.streamClosed("cannot send: ${e.message}")
        } finally {
            winding = true
            try {
                recordLeftoverChanges()
            } finally {
                try {
                    endStream(reader, writer, gracefully = ended)
                } finally {
                    session.close()
                }
            }
        }
        return SyncResult(
            finished = session.status == SyncSession.Status.FINISHED,
            failure = session.failure,
            deferredKeys = session.deferredKeys.toSet(),
            hasUnsentChanges = session.hasUnsentChanges,
            missingAssets = session.missingAssets,
            outOfSpace = session.outOfSpace,
            stats = session.stats.copy(),
        )
    }

    /** Local changes reported but not yet handled still go into the index, for the next session. */
    private fun recordLeftoverChanges() {
        synchronized(acceptLock) { accepting = false }
        if (session.isActive) session.streamClosed("the session stopped")
        for (event in generateSequence { events.poll() }) {
            if (event is Event.LocalChange) session.recordLocalChange(event.key, event.hash, event.size, event.atMillis)
        }
    }

    /** Closes the stream once neither thread uses it any more. */
    private fun endStream(reader: Thread, writer: Thread, gracefully: Boolean) {
        try {
            if (gracefully) {
                val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(closeTimeoutMillis)
                outgoing.put(endOfOutput)
                if (writer.endsBy(deadline)) {
                    try {
                        stream.finishOutput()
                    } catch (_: IOException) {
                        // The peer is gone; the reader finds out too.
                    }
                    reader.endsBy(deadline)
                }
            }
        } finally {
            stream.abort()
            // The writer may be waiting for a frame rather than for the stream.
            writer.interrupt()
            try {
                val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(closeTimeoutMillis)
                writer.endsBy(deadline)
                reader.endsBy(deadline)
            } finally {
                closeQuietly(stream)
            }
        }
    }

    private fun Thread.endsBy(deadline: Long): Boolean {
        // join(0) would wait forever.
        join(TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceAtLeast(1))
        return !isAlive
    }

    private fun send(frames: List<WireFrame>) {
        for (frame in frames) outgoing.put(FrameCodec.encode(frame))
    }

    private fun readLoop() {
        val input = BufferedInputStream(stream.input)
        try {
            while (!winding) {
                val frame = FrameCodec.read(input) ?: break
                events.add(Event.Frame(frame))
            }
            events.add(Event.InputEnded(null))
        } catch (e: IOException) {
            events.add(Event.InputEnded(e))
        } catch (e: OutOfMemoryError) {
            // Nobody else would catch it on this thread, and it would end the whole app.
            events.add(Event.InputEnded(IOException("no memory for a frame", e)))
        }
        // Up to the end of the stream, whatever it is: unread bytes would reset the peer (see the class).
        try {
            val rest = ByteArray(8 * 1024)
            do { val count = input.read(rest) } while (count >= 0)
        } catch (_: IOException) {
        }
    }

    private fun writeLoop() {
        val output = BufferedOutputStream(stream.output)
        try {
            while (true) {
                val next = outgoing.take()
                if (next === endOfOutput) break
                output.write(next as ByteArray)
                if (outgoing.isEmpty()) output.flush()
            }
            output.flush()
        } catch (e: IOException) {
            events.add(Event.OutputFailed(e))
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun closeQuietly(closeable: Closeable) {
        try {
            closeable.close()
        } catch (_: IOException) {
        }
    }
}
