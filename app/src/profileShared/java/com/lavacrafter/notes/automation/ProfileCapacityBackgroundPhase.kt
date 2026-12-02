// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

/**
 * Opt-in post-trajectory phase for the phase6-capacity-v1 background gate (Phase 6 §84).
 *
 * It runs only after the 2+30 raw is closed and published, so the formal raw never contains it,
 * and writes its own file. Two rounds, each with its own return to the foreground: HOME then the
 * system's own UI_HIDDEN, and HOME then the host's `am send-trim-memory BACKGROUND`. PSS is read
 * with the raw's `Debug.getPss()` at fixed offsets after the callback. The RUNNING_* pressure
 * ladder is deliberately absent: those trims must precede HOME (levels only increase) and would
 * release memory first, making this gate easier to pass, so the ladder needs its own process.
 * Records only; no GC, trim, release or extra wait beyond the fixed schedule.
 */
internal class ProfileCapacityBackgroundPhase {
    private val callbacks = ArrayList<Pair<Int, Long>>()
    private var callbackCount = 0L

    @Synchronized
    fun onTrimMemory(level: Int, atNanos: Long) {
        callbackCount++
        if (callbacks.size < MAX_CALLBACKS) callbacks += level to atNanos
    }

    /** The first delivered level accepted by [accept] at or after [sinceNanos]. */
    @Synchronized
    fun firstCallbackAfter(sinceNanos: Long, accept: (Int) -> Boolean): Pair<Int, Long>? =
        callbacks.firstOrNull { (level, at) -> at >= sinceNanos && accept(level) }

    @Synchronized
    fun callbackSnapshot(): Map<String, Any?> = mapOf(
        "count" to callbackCount, "maxRecorded" to MAX_CALLBACKS,
        "callbacks" to callbacks.map { (level, at) -> mapOf("level" to level, "atNanos" to at) },
    )

    companion object {
        const val CONTRACT = "phase6-capacity-background-phase-v1"
        const val SCOPE = "post-trajectory;after-final-raw-publication;separate-file;record-only;not-pressure-ladder"
        const val UI_HIDDEN = 20
        const val BACKGROUND = 40
        const val MAX_CALLBACKS = 64
        /**
         * Phase 6 §95 diagnostic only: at UI_HIDDEN also release every app tile after the callback.
         * A gate APK keeps it false; a diagnostic APK is frozen with it true and says so.
         */
        const val UI_HIDDEN_RELEASE_ALL_DIAGNOSTIC = false
        const val STEP_TIMEOUT_MS = 20_000L
        const val RESTORE_TIMEOUT_MS = 10_000L

        /** 0.5s cadence; the last read starts before 5s so it lands inside the gate's 4-5s window. */
        val READ_OFFSETS_MS = listOf(500L, 1_000L, 1_500L, 2_000L, 2_500L, 3_000L, 3_500L, 4_000L, 4_500L, 4_900L)

        /** Frames kept per restore timeline (about 3s at 120Hz). */
        const val MAX_TIMELINE_FRAMES = 400

        /**
         * One polled frame, reduced to each pane's and layer's share of its required area: HIGH,
         * LOW (low plus near-high) and missing (missing plus invalid). Shows which layer returns
         * last, and each pane's identity with why the frame was not accepted (§90); record-only,
         * the gate still uses [fullHigh] and the host's own re-check.
         */
        fun frameSummary(frame: Map<String, Any?>): Map<String, Any?> = mapOf(
            "frameToken" to frame["frameToken"], "drawnAtNanos" to frame["drawnAtNanos"],
            "committedAtNanos" to frame["committedAtNanos"], "accepted" to frame["accepted"],
            "currentIdentityOwners" to frame["currentIdentityOwners"],
            "rejections" to frame["rejections"], "identityDiffs" to frame["identityDiffs"],
            "panes" to (frame["panes"] as? List<*>).orEmpty().map { pane ->
                val map = pane as? Map<*, *>
                val identity = map?.get("identity") as? Map<*, *>
                mapOf("paneId" to identity?.get("paneId"), "ownerId" to identity?.get("ownerId"), "identity" to identity,
                    "layers" to (map?.get("layers") as? List<*>).orEmpty().map { item ->
                        val layer = item as? Map<*, *>
                        fun area(vararg keys: String) = keys.sumOf { (layer?.get(it) as? Number)?.toDouble() ?: 0.0 }
                        val required = area("requiredArea")
                        fun share(value: Double) = if (required > 0) value / required else null
                        mapOf("layer" to layer?.get("layer"), "contentValid" to layer?.get("contentValid"),
                            "applicability" to layer?.get("applicability"), "unknownReason" to layer?.get("unknownReason"),
                            "high" to share(area("highArea")), "low" to share(area("lowArea", "nearHighArea")),
                            "missing" to share(area("missingArea", "invalidContentArea")))
                    })
            },
        )

        fun accepts(level: String, delivered: Int): Boolean =
            if (level == "UI_HIDDEN") delivered == UI_HIDDEN else delivered >= BACKGROUND

        /**
         * Every pane's pdf and ink layers are current, valid and fully HIGH; the same rule as
         * analyze_phase41c_memory's quality scope. The host re-checks the recorded frame itself.
         */
        fun fullHigh(frame: Map<String, Any?>?, panes: Int): Boolean {
            val list = frame?.get("panes") as? List<*> ?: return false
            if (list.size != panes) return false
            return list.all { pane ->
                val layers = (pane as? Map<*, *>)?.get("layers") as? List<*> ?: return@all false
                layers.size == 2 && layers.mapNotNull { (it as? Map<*, *>)?.get("layer") }.toSet() == setOf("pdf", "ink") &&
                    layers.all { layerFullHigh(it as? Map<*, *>) }
            }
        }

        private fun layerFullHigh(layer: Map<*, *>?): Boolean {
            if (layer == null || layer["contentValid"] != true) return false
            if (layer["applicability"] == "not-applicable") return true
            if (layer["applicability"] != "applicable") return false
            val required = (layer["requiredArea"] as? Number)?.toDouble() ?: return false
            val values = listOf("missingArea", "lowArea", "nearHighArea", "invalidContentArea", "highArea")
                .map { (layer[it] as? Number)?.toDouble() ?: return false }
            if (!required.isFinite() || required <= 0 || values.any { !it.isFinite() || it < 0 }) return false
            return values.take(4).sum() <= required * 1e-6 && values[4] >= required * (1 - 1e-6)
        }
    }
}
