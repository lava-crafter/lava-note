// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.performance

import com.lavacrafter.notes.BuildConfig

/**
 * Systrace slices for the Profile measurement build only (Phase 8B diagnostic). The flag is a compile-time
 * constant, so release-like variants run [block] with no trace call and no allocation. Observational only.
 */
internal object MeasurementTrace {
    /**
     * Unpaired markers for a composable body, where a try/finally around composable calls is not available. The
     * caller must reach [end] on every path through the code after [begin] (Phase 9B record §11 diagnostic).
     */
    @Suppress("NOTHING_TO_INLINE")
    inline fun begin(name: String) {
        if (BuildConfig.ENABLE_CANVAS_MEASUREMENT_DETAILS) android.os.Trace.beginSection(name)
    }

    @Suppress("NOTHING_TO_INLINE")
    inline fun end() {
        if (BuildConfig.ENABLE_CANVAS_MEASUREMENT_DETAILS) android.os.Trace.endSection()
    }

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
