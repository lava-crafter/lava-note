// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

internal object EraserRadius {
    fun screenRadiusPx(eraserSize: Float): Float {
        return (eraserSize / 2f).coerceAtLeast(0f)
    }

    fun documentRadius(eraserSize: Float, viewportScale: Float): Float {
        return screenRadiusPx(eraserSize) / viewportScale.coerceAtLeast(MIN_VIEWPORT_SCALE)
    }

    private const val MIN_VIEWPORT_SCALE = 0.001f
}
