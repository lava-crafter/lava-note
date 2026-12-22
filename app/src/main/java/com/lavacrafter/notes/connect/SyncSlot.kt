// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.connect

import com.lavacrafter.notes.sync.engine.SyncStream
import com.lavacrafter.notes.sync.merge.TieBreak

/**
 * The one place for a session: the index and the state store serve one session at a time. It also
 * settles what happens when both devices open a stream to each other at once. Aborting a session is
 * always safe, whatever it was doing: what it stored stays valid and the next one goes on from there.
 *
 * Thread-safe and never blocking, so a Binder thread can ask it.
 */
internal class SyncSlot {
    /** The right to run one session. Whoever took it ends it with [SyncStream.close] through [close] and with [release]. */
    class Claim internal constructor(
        val deviceId: String,
        /** This device's ID, for a session it opens; null when the other device opened it. */
        private val openedBy: String?,
        private var stream: SyncStream?,
    ) {
        private var cancelled = false

        val isOutgoing: Boolean get() = openedBy != null

        /** The session was given up, not failed: something else takes care of what comes next. */
        val isCancelled: Boolean get() = synchronized(this) { cancelled }

        /** Hands over the stream of an outgoing session. False when it is no longer wanted; the caller closes it then. */
        fun attach(stream: SyncStream): Boolean = synchronized(this) {
            if (!cancelled) this.stream = stream
            !cancelled
        }

        fun stream(): SyncStream? = synchronized(this) { stream }

        /** Ends the session early, from any thread. */
        fun cancel() {
            synchronized(this) {
                cancelled = true
                stream
            }?.abort()
        }

        fun close() {
            stream()?.run {
                abort()
                close()
            }
        }

        /** Both devices opened a stream at once: only the one opened by the smaller device ID stays. */
        internal fun yieldsTo(deviceId: String): Boolean =
            isCancelled || (deviceId == this.deviceId && (openedBy == null || TieBreak.compareDeviceIds(openedBy, deviceId) > 0))
    }

    private var current: Claim? = null

    val isBusy: Boolean @Synchronized get() = current != null

    /** Whoever has the slot now. */
    val holder: Claim? @Synchronized get() = current

    /** For a session this device opens; null when another one has the slot. */
    @Synchronized
    fun claim(deviceId: String, localDeviceId: String): Claim? {
        if (current != null) return null
        return Claim(deviceId, localDeviceId, null).also { current = it }
    }

    /**
     * For a [stream] that [deviceId] opened; null refuses it. A second stream from the device whose
     * stream is being served replaces the first: most likely that device started again.
     */
    fun offer(deviceId: String, stream: SyncStream): Claim? {
        val old: Claim?
        val new: Claim
        synchronized(this) {
            old = current
            if (old != null && !old.yieldsTo(deviceId)) return null
            new = Claim(deviceId, null, stream)
            current = new
        }
        old?.cancel()
        return new
    }

    /** The session of [claim] is over. Leaves the slot to a claim that has replaced it. */
    @Synchronized
    fun release(claim: Claim) {
        if (current === claim) current = null
    }

    /** Gives up the session with [deviceId], if it has the slot. */
    fun cancel(deviceId: String) {
        synchronized(this) { current?.takeIf { it.deviceId == deviceId } }?.cancel()
    }
}
