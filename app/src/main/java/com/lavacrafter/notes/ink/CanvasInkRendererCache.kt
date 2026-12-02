// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

/** Keep the SDK's software Path and default hardware strategies separate per drawing owner. */
internal class CanvasInkRendererCache<R : Any>(private val create: (forcePathRendering: Boolean) -> R) {
    private var software: R? = null
    private var hardware: R? = null

    fun renderer(hardwareAccelerated: Boolean): R = if (hardwareAccelerated) {
        hardware ?: create(false).also { hardware = it }
    } else {
        software ?: create(true).also { software = it }
    }

    /** Drop this owner's references; this is not a claim of immediate native/GPU release. */
    fun clear() {
        software = null
        hardware = null
    }
}
