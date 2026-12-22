// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.connect

/** The delay after the given number of earlier failures in a row. */
internal fun retryDelayMillis(earlierFailures: Int): Long = RETRY_DELAYS_MILLIS[earlierFailures.coerceIn(RETRY_DELAYS_MILLIS.indices)]

private val RETRY_DELAYS_MILLIS = longArrayOf(5_000, 30_000, 120_000, 600_000)

/**
 * Decides which device to open a session to, and when: when a device becomes ready, some seconds
 * after local changes, again when a session left something unsent, and after a growing delay when one
 * failed. Only state and arithmetic; the caller passes the time and does the rest.
 */
internal class SyncScheduler {
    private class Entry {
        var ready = false

        /** A session is wanted from this time on. */
        var wantedAt: Long? = null

        /** When the first and the latest change since the last session were made. */
        var firstChangeAt: Long? = null
        var lastChangeAt = 0L

        /** No session before this time, whatever is wanted. */
        var notBefore = Long.MIN_VALUE
        var failures = 0
        var unsentInARow = 0

        /** The changes were made when the app was left, and no session has begun since. */
        var hurried = false

        fun dueAt(): Long? {
            val change = firstChangeAt?.let { minOf(lastChangeAt + QUIET_MILLIS, it + MAX_CHANGE_DELAY_MILLIS) }
            val wanted = listOfNotNull(wantedAt, change).minOrNull() ?: return null
            return maxOf(wanted, notBefore)
        }
    }

    class Due(val deviceId: String, val at: Long)

    private val entries = LinkedHashMap<String, Entry>()

    /** The ready device whose session is due first. */
    fun next(): Due? = entries.filterValues { it.ready }
        .mapNotNull { (id, entry) -> entry.dueAt()?.let { Due(id, it) } }
        .minByOrNull { it.at }

    fun setReady(deviceId: String, ready: Boolean, now: Long) {
        val entry = entries.getOrPut(deviceId) { Entry() }
        if (ready && !entry.ready) {
            entry.wantedAt = now
            entry.notBefore = now
            entry.failures = 0
            entry.unsentInARow = 0
        }
        entry.ready = ready
    }

    fun remove(deviceId: String) {
        entries.remove(deviceId)
    }

    /** This device has something new for every device but [except]. */
    fun changed(now: Long, except: String? = null) {
        for ((id, entry) in entries) {
            if (id == except) continue
            if (entry.firstChangeAt == null) entry.firstChangeAt = now
            entry.lastChangeAt = now
        }
    }

    /** No time to wait for further changes: what has changed goes out now. */
    fun hurry(now: Long) {
        for (entry in entries.values) {
            if (entry.firstChangeAt == null) continue
            entry.wantedAt = now
            entry.hurried = true
        }
    }

    /** Whether something that [hurry] was for still waits, for a device that can be reached. */
    val isHurried: Boolean get() = entries.values.any { it.hurried && it.ready }

    /** Every device should be asked again now. */
    fun wantAll(now: Long) = entries.values.forEach { it.wantedAt = now }

    /** A session with the device begins, whoever opened it, and takes care of all that was wanted. */
    fun started(deviceId: String) {
        val entry = entries[deviceId] ?: return
        entry.wantedAt = null
        entry.firstChangeAt = null
        entry.hurried = false
    }

    fun failed(deviceId: String, now: Long) {
        val entry = entries[deviceId] ?: return
        entry.wantedAt = now
        entry.notBefore = now + retryDelayMillis(entry.failures++)
    }

    fun succeeded(deviceId: String, hasUnsentChanges: Boolean, now: Long) {
        val entry = entries[deviceId] ?: return
        entry.failures = 0
        entry.notBefore = now
        if (!hasUnsentChanges) {
            entry.unsentInARow = 0
            return
        }
        // Normally the next session sends it. Slow down if something never gets across.
        val round = entry.unsentInARow++
        entry.wantedAt = now + if (round < UNSENT_QUICK_ROUNDS) UNSENT_DELAY_MILLIS else retryDelayMillis(round - UNSENT_QUICK_ROUNDS)
    }

    companion object {
        const val QUIET_MILLIS = 3_000L

        /** Changes that never stop still go out this long after the first. */
        const val MAX_CHANGE_DELAY_MILLIS = 30_000L
        const val UNSENT_DELAY_MILLIS = 1_000L
        const val UNSENT_QUICK_ROUNDS = 3
    }
}
