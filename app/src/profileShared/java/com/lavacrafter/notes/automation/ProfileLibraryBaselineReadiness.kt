// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

/** Main-thread lifecycle gate. First focus may arrive after HOME commit; losing it is sticky. */
internal class ProfileLibraryBaselineReadiness(private val startedAtNanos: Long) {
    val deadlineAtNanos = startedAtNanos + ProfileLibraryBaselineState.READINESS_TIMEOUT
    private var resumed = false
    private var resumedAtNanos: Long? = null
    private var firstFocusedAtNanos: Long? = null
    private var hasFocus = false
    private var checkedAtNanos: Long? = null
    private var foreground: Map<String, Boolean>? = null
    private var homeFrameReady = false
    private var failure: String? = null
    private val events = mutableListOf<Map<String, Any>>()

    private fun fail(reason: String) { if (failure == null) failure = reason }

    private fun record(atNanos: Long, event: String) {
        if (atNanos < startedAtNanos || (events.lastOrNull()?.get("atNanos") as? Long ?: startedAtNanos) > atNanos) {
            fail("Lifecycle clock reversed")
        } else if (events.size == 64) {
            fail("Lifecycle evidence overflow")
        } else {
            events.add(mapOf("event" to event, "atNanos" to atNanos))
        }
    }

    fun onResume(atNanos: Long) {
        resumed = true
        if (resumedAtNanos == null) {
            resumedAtNanos = atNanos
            record(atNanos, "resumed")
        }
    }

    fun onPause(atNanos: Long) {
        resumed = false
        record(atNanos, "paused")
        fail("Activity paused")
    }

    /** Returns true for a real loss after any first gain, even before readiness. */
    fun onFocusChanged(atNanos: Long, focused: Boolean): Boolean {
        val lost = !focused && firstFocusedAtNanos != null
        if (focused && !hasFocus) {
            record(atNanos, "focus-gained")
            if (firstFocusedAtNanos == null) firstFocusedAtNanos = atNanos
        } else if (lost && hasFocus) {
            record(atNanos, "focus-lost")
        }
        hasFocus = focused
        if (lost) fail("Window focus lost after first gain")
        return lost
    }

    fun observe(atNanos: Long, value: Map<String, Boolean>, homeFrameReady: Boolean): Boolean {
        // Save the failing values BEFORE any check; readiness waits never erase a failure.
        if (checkedAtNanos != null && atNanos < checkedAtNanos!!) fail("Readiness clock reversed")
        foreground = value.toMap()
        checkedAtNanos = atNanos
        this.homeFrameReady = homeFrameReady
        if (value.keys != setOf("interactive", "unlocked", "focused")) fail("Foreground schema")
        if (value["interactive"] != true) fail("Device is not interactive")
        if (value["unlocked"] != true) fail("Device is locked")
        if (value["focused"] == true && firstFocusedAtNanos == null) {
            firstFocusedAtNanos = atNanos
            hasFocus = true
            record(atNanos, "focus-observed")
        } else if (value["focused"] != true && firstFocusedAtNanos != null) {
            onFocusChanged(atNanos, false)
        }
        if (atNanos < startedAtNanos || (events.lastOrNull()?.get("atNanos") as? Long ?: startedAtNanos) > atNanos) {
            fail("Readiness clock reversed")
        }
        if (atNanos > deadlineAtNanos) fail("Readiness exceeded original 10s deadline")
        check(failure == null) { failure ?: "Readiness failed" }
        return resumed && value.values.all { it } && homeFrameReady
    }

    fun timedOut() { fail("Readiness exceeded original 10s deadline") }

    fun snapshot(): Map<String, Any?> = mapOf(
        "deadlineAtNanos" to deadlineAtNanos, "resumedAtNanos" to resumedAtNanos,
        "firstFocusedAtNanos" to firstFocusedAtNanos, "foregroundCheckedAtNanos" to checkedAtNanos,
        "resumed" to resumed, "homeFrameReady" to homeFrameReady,
        "foreground" to foreground, "failure" to failure, "events" to events.toList(),
    )
}
