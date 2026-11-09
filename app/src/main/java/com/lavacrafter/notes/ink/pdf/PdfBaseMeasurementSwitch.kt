package com.lavacrafter.notes.ink.pdf

import com.lavacrafter.notes.BuildConfig

/**
 * Isolated tiles-only experiment (Phase 9 §7 stage A): the canvas PDF BASE is neither requested
 * nor, therefore, drawn, so presentation falls back only to resident HIGH of any bucket. This is
 * not the BASE deletion; it exists so one APK can measure both arms. Only measurement builds can
 * turn it on, once per process before any note opens; production never reaches it.
 */
internal object PdfBaseMeasurementSwitch {
    @Volatile
    var baseDisabled: Boolean = false
        private set

    fun disableBaseForMeasurement() {
        check(BuildConfig.ENABLE_CANVAS_MEASUREMENT_DETAILS) { "PDF BASE switch is measurement-only" }
        baseDisabled = true
    }

    @androidx.annotation.VisibleForTesting
    internal fun setForTest(disabled: Boolean) { baseDisabled = disabled }

    /** Recorded with every measured workload so the two arms cannot be confused. */
    val mode: String get() = if (baseDisabled) "disabled-for-measurement" else "enabled"
}
