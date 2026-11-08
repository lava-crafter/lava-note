package com.lavacrafter.notes.performance

import com.lavacrafter.notes.BuildConfig

/**
 * Systrace slices for the Profile measurement build only (Phase 8B diagnostic). The flag is a compile-time
 * constant, so release-like variants run [block] with no trace call and no allocation. Observational only.
 */
internal object MeasurementTrace {
    inline fun <T> section(name: String, block: () -> T): T {
        if (!BuildConfig.ENABLE_CANVAS_MEASUREMENT_DETAILS) return block()
        android.os.Trace.beginSection(name)
        try {
            return block()
        } finally {
            android.os.Trace.endSection()
        }
    }
}
