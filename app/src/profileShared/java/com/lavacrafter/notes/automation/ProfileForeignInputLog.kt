// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

/**
 * Touch events that reached the measurement Activity without the harness dispatching them: a real
 * touch on the device, or a system-delivered CANCEL. Phase 6 §82 lost an edit when the harness
 * eraser stream turned into CANCEL after its DOWN and the preserved evidence could not say why.
 * Records only; it never consumes, alters or reorders input. Bounded samples plus a full count.
 */
internal class ProfileForeignInputLog {
    private var events = 0L
    private val samples = ArrayList<Map<String, Any?>>()

    @Synchronized
    fun record(
        observedAtNanos: Long,
        eventTimeUptimeMs: Long,
        action: Int,
        toolType: Int,
        source: Int,
        deviceId: Int,
        pointerCount: Int,
        x: Float,
        y: Float,
    ) {
        events++
        if (samples.size < MAX_SAMPLES) samples += mapOf(
            "observedAtNanos" to observedAtNanos, "eventTimeUptimeMs" to eventTimeUptimeMs,
            "actionMasked" to action, "toolType" to toolType, "source" to source, "deviceId" to deviceId,
            "pointerCount" to pointerCount, "x" to x, "y" to y,
        )
    }

    @Synchronized
    fun snapshot(): Map<String, Any?> = mapOf(
        "contract" to CONTRACT, "scope" to SCOPE, "events" to events,
        "maxSamples" to MAX_SAMPLES, "samples" to samples.toList(),
    )

    companion object {
        const val CONTRACT = "phase6-foreign-input-v1"
        const val SCOPE = "activity-touch-events-not-dispatched-by-harness;record-only"
        const val MAX_SAMPLES = 32
    }
}
