// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.engine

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
    /** Local changes came in after the last announcement; run another session to send them. */
    val hasUnsentChanges: Boolean,
    val stats: SyncStats,
)

/**
 * Runs one [SyncSession] over a byte stream (on Android, the file descriptor the transport hands
 * over). One thread reads frames, one writes them, and the session itself runs on the thread that
 * calls [run], so the repository and state store are only ever touched from there. Writing on its
 * own thread means both sides can send large replies at the same time without deadlocking on full
 * stream buffers.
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
        data object LocalChange : Event
        class InputEnded(val error: IOException?) : Event
        class OutputFailed(val error: IOException) : Event
    }

    private val events = LinkedBlockingQueue<Event>()
    private val outgoing = LinkedBlockingQueue<Any>()
    private val endOfOutput = Any()

    /** Tells the running session that the app recorded a local change. Safe from any thread. */
    fun notifyLocalChange() {
        events.put(Event.LocalChange)
    }

    fun run(): SyncResult {
        val reader = Thread({ readLoop() }, "sync-reader").apply { isDaemon = true }
        val writer = Thread({ writeLoop() }, "sync-writer").apply { isDaemon = true }
        reader.start()
        writer.start()
        try {
            send(session.start())
            while (session.isActive) {
                when (val event = events.poll(idleTimeoutMillis, TimeUnit.MILLISECONDS)) {
                    null -> session.streamClosed("no frame from the peer for $idleTimeoutMillis ms")
                    is Event.Frame -> send(session.receive(event.frame))
                    Event.LocalChange -> send(session.localChanged())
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
