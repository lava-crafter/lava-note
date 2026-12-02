// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.model

import kotlinx.serialization.Serializable

@Serializable
data class PressureResponse(
    val minPressure: Float = 0f,
    val maxPressure: Float = 1f,
    val minWidthRatio: Float = 0.68f,
) {
    init {
        require(minPressure.isFinite() && maxPressure.isFinite())
        require(minPressure >= 0f && maxPressure <= 1f && minPressure < maxPressure)
        require(minWidthRatio.isFinite() && minWidthRatio in 0f..1f)
    }

    fun widthMultiplier(pressure: Float): Float {
        if (pressure < 0f || !pressure.isFinite()) return 1f
        val fraction = ((pressure - minPressure) / (maxPressure - minPressure)).coerceIn(0f, 1f)
        return minWidthRatio + fraction * (1f - minWidthRatio)
    }
}
