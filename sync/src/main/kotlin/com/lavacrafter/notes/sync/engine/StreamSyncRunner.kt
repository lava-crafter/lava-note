// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.engine

import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.wire.FrameCodec
import com.lavacrafter.notes.sync.wire.SyncProtocolException
import com.lavacrafter.notes.sync.wire.WireFrame
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** How a session over a stream ended. */
data class SyncResult(
    val finished: Boolean,
    val failure: String?,
    val deferredKeys: Set<ObjectKey>,
    /** The peer has not confirmed everything this side has ([SyncSession.hasUnsentChanges]); run another session. */
    val hasUnsentChanges: Boolean,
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
 * [run] closes both streams before it returns. An exception from the repository or the state
 * store ends [run] with that exception.
 */
class StreamSyncRunner(
    private val session: SyncSession,
    private val input: InputStream,
    private val output: OutputStream,
    /** Fails the session when the peer sends nothing for this long. */
    private val idleTimeoutMillis: Long = 60_000,
) {
    private sealed interface Event {
        class Frame(val frame: WireFrame) : Event
        class LocalChange(val key: ObjectKey, val hash: ContentHash?, val size: Long) : Event
        class InputEnded(val error: IOException?) : Event
        class OutputFailed(val error: IOException) : Event
    }

    private val events = LinkedBlockingQueue<Event>()
    private val outgoing = LinkedBlockingQueue<Any>()
    private val endOfOutput = Any()

    private val acceptLock = Any()
    private var accepting = true

    /**
     * Records that the app changed [key] to content with [hash] and [size] (null hash: deleted), on
     * the session's thread, and lets the session send it. Safe from any thread. Changes reported
     * before [run] returns are recorded before it returns. Returns false once [run] has ended: record
     * the change with [SyncIndex.recordLocalHash] then.
     */
    fun notifyLocalChange(key: ObjectKey, hash: ContentHash?, size: Long): Boolean = synchronized(acceptLock) {
        if (accepting) events.put(Event.LocalChange(key, hash, size))
        accepting
    }

    fun run(): SyncResult {
        val reader = Thread({ readLoop() }, "sync-reader").apply { isDaemon = true }
        val writer = Thread({ writeLoop() }, "sync-writer").apply { isDaemon = true }
        reader.start()
        writer.start()
        try {
            send(session.start())
            // Only frames from the peer count as a sign of life; local changes do not.
            var deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(idleTimeoutMillis)
            while (session.isActive) {
                val left = deadline - System.nanoTime()
                val event = if (left > 0) events.poll(left, TimeUnit.NANOSECONDS) else null
                when (event) {
                    null -> session.streamClosed("no frame from the peer for $idleTimeoutMillis ms")
                    is Event.Frame -> {
                        deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(idleTimeoutMillis)
                        send(session.receive(event.frame))
                    }
                    is Event.LocalChange -> send(session.recordLocalChange(event.key, event.hash, event.size))
                    is Event.InputEnded -> session.streamClosed(
                        event.error?.let { "stream failed: ${it.message}" } ?: "peer closed the stream",
                    )
                    is Event.OutputFailed -> session.streamClosed("writing failed: ${event.error.message}")
                }
            }
        } catch (e: SyncProtocolException) {
            // Only encoding throws this here: a frame this side built is too large to send.
            session.streamClosed("cannot send: ${e.message}")
        } finally {
            synchronized(acceptLock) { accepting = false }
            if (session.isActive) session.streamClosed("the session stopped")
            // Local changes reported but not yet handled still go into the index, for the next session.
            for (event in generateSequence { events.poll() }) {
                if (event is Event.LocalChange) session.recordLocalChange(event.key, event.hash, event.size)
            }
            outgoing.put(endOfOutput)
            writer.join(idleTimeoutMillis)
            closeQuietly(output)
            closeQuietly(input)
        }
        return SyncResult(
            finished = session.status == SyncSession.Status.FINISHED,
            failure = session.failure,
            deferredKeys = session.deferredKeys.toSet(),
            hasUnsentChanges = session.hasUnsentChanges,
            stats = session.stats.copy(),
        )
    }

    private fun send(frames: List<WireFrame>) {
        for (frame in frames) outgoing.put(FrameCodec.encode(frame))
    }

    private fun readLoop() {
        val stream = BufferedInputStream(input)
        try {
            while (true) {
                val frame = FrameCodec.read(stream) ?: break
                events.put(Event.Frame(frame))
            }
            events.put(Event.InputEnded(null))
        } catch (e: IOException) {
            events.put(Event.InputEnded(e))
        }
    }

    private fun writeLoop() {
        val stream = BufferedOutputStream(output)
        try {
            while (true) {
                val next = outgoing.take()
                if (next === endOfOutput) break
                stream.write(next as ByteArray)
                if (outgoing.isEmpty()) stream.flush()
            }
            stream.flush()
        } catch (e: IOException) {
            events.put(Event.OutputFailed(e))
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
