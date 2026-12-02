// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

/** Clock-only fixed-window policy shared by the real collector and fake-clock tests. */
internal class ProfileLibraryBaselineWindow(readyAtNanos: Long, val startedAtNanos: Long) {
    val endedAtNanos = startedAtNanos + ProfileLibraryBaselineState.WINDOW
    private var lastPssAtNanos: Long? = null

    init {
        require(readyAtNanos > 0 && startedAtNanos >= readyAtNanos + ProfileLibraryBaselineState.SETTLE)
        require(startedAtNanos <= readyAtNanos + ProfileLibraryBaselineState.SETTLE + 250_000_000L)
    }

    fun shouldSample(now: Long): Boolean = now >= startedAtNanos && now + 50_000_000L < endedAtNanos
    fun pssDue(now: Long): Boolean = lastPssAtNanos?.let { now - it >= 500_000_000L } ?: true
    fun pssCollected(now: Long) { lastPssAtNanos = now }
    fun validInterval(start: Long, at: Long, end: Long): Boolean =
        startedAtNanos <= start && start <= at && at <= end && end <= endedAtNanos
    fun validFinish(now: Long): Boolean = now in endedAtNanos..(endedAtNanos + 250_000_000L)
}
