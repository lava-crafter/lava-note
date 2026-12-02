// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

internal const val ENABLE_VERBOSE_TOUCH_LOGS = false

internal fun logCanvasDebug(tag: String = "CanvasScreen", message: () -> String) {
    if (ENABLE_VERBOSE_TOUCH_LOGS) {
        android.util.Log.d(tag, message())
    }
}
