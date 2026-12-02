// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

/** Passive scalar-only timing evidence for naturally delivered root draws and frame commits. */
internal class ProfileClosedFrameProbe(private val capacity: Int = 64) {
    class Ticket internal constructor(val cycle: Int, val sequence: Long, val drawAtNanos: Long)

    private data class Window(
        val cycle: Int, val closeStartedAtNanos: Long,
        var drawAtNanos: Long? = null, var committedAtNanos: Long? = null,
        var observedAtNanos: Long? = null, var tabCount: Int? = null,
        var ownerCount: Int? = null, var hardwareAccelerated: Boolean? = null,
        var invalidTimingReason: String? = null,
        var frameSequence: Long? = null,
    )
    private val lock = Any()
    private val history = ArrayDeque<Window>()
    private var activeCycle: Int? = null
    private var lastCycle: Int? = null
    private var droppedWindowCount = 0L
    private var sequence = 0L

    init { require(capacity > 0) }

    fun beginClose(cycle: Int, startedAtNanos: Long) = synchronized(lock) {
        require(lastCycle?.let { cycle > it } ?: true) { "close cycles must increase" }
        lastCycle = cycle
        if (history.size == capacity) { history.removeFirst(); droppedWindowCount++ }
        history.addLast(Window(cycle, startedAtNanos))
        activeCycle = cycle
    }

    fun onRootDraw(atNanos: Long, tabCount: Int, ownerCount: Int, hardwareAccelerated: Boolean): Ticket? = synchronized(lock) {
        val w = history.lastOrNull()?.takeIf { it.cycle == activeCycle } ?: return@synchronized null
        if (tabCount != 0 || ownerCount != 0 || !hardwareAccelerated || w.drawAtNanos != null ||
            w.invalidTimingReason != null) return@synchronized null
        if (atNanos < w.closeStartedAtNanos) {
            w.invalidTimingReason = "draw-before-close"
            w.observedAtNanos = atNanos
            return@synchronized null
        }
        w.drawAtNanos = atNanos; w.observedAtNanos = atNanos
        w.tabCount = tabCount; w.ownerCount = ownerCount; w.hardwareAccelerated = hardwareAccelerated
        w.frameSequence = ++sequence
        Ticket(w.cycle, sequence, atNanos)
    }

    fun onCommit(ticket: Ticket, atNanos: Long) = synchronized(lock) {
        val w = history.firstOrNull { it.cycle == ticket.cycle } ?: return@synchronized
        if (w.drawAtNanos != ticket.drawAtNanos || w.frameSequence != ticket.sequence ||
            w.committedAtNanos != null || w.invalidTimingReason != null) return@synchronized
        w.observedAtNanos = atNanos
        if (atNanos < ticket.drawAtNanos) w.invalidTimingReason = "commit-before-draw"
        else w.committedAtNanos = atNanos
    }

    fun endClose(cycle: Int) = synchronized(lock) { if (activeCycle == cycle) activeCycle = null }

    fun snapshot(): Map<String, Any?> = synchronized(lock) {
        val rows = history.map { w ->
            mapOf<String, Any?>("cycle" to w.cycle, "closeStartedAtNanos" to w.closeStartedAtNanos,
                "drawAtNanos" to w.drawAtNanos, "committedAtNanos" to w.committedAtNanos,
                "observedAtNanos" to w.observedAtNanos, "tabCount" to w.tabCount,
                "ownerCount" to w.ownerCount, "hardwareAccelerated" to w.hardwareAccelerated,
                "invalidTimingReason" to w.invalidTimingReason, "frameSequence" to w.frameSequence)
        }
        mapOf("scope" to "opt-in-natural-root-draw/frame-commit-only;not-gpu-fence-or-native-release-evidence",
            "capacity" to capacity, "droppedWindowCount" to droppedWindowCount,
            "activeCycle" to activeCycle, "history" to rows)
    }
}
