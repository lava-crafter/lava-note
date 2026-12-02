// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import com.lavacrafter.notes.model.PressureResponse
import kotlinx.serialization.Serializable

@Serializable
data class AdvancedPressureSettings(
    val minPressure: Float = 0f,
    val maxPressure: Float = 1f,
    val minWidth: Float = 0.68f,
    val maxWidth: Float = 1f,
) {
    init {
        require(minPressure.isFinite() && maxPressure.isFinite())
        require(minPressure >= 0f && maxPressure <= 1f && maxPressure - minPressure >= 0.00999f)
        require(minWidth.isFinite() && maxWidth.isFinite())
        require(minWidth >= MIN_WIDTH && maxWidth <= MAX_WIDTH && minWidth <= maxWidth)
    }

    val response: PressureResponse
        get() = PressureResponse(minPressure, maxPressure, minWidth / maxWidth)

    companion object {
        const val MIN_WIDTH = 0.25f
        const val MAX_WIDTH = 40f
    }
}
