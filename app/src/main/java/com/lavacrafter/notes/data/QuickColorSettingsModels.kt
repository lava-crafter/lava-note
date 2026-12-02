// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import kotlinx.serialization.Serializable

@Serializable
enum class QuickColorFamily {
    PEN,
    HIGHLIGHTER,
}

@Serializable
data class QuickColorSettingsSnapshot(
    val version: Int = 1,
    val penColors: List<Int> = DefaultPenColors,
    val highlighterColors: List<Int> = DefaultHighlighterColors,
    val lastPenIndex: Int? = null,
    val lastHighlighterIndex: Int? = null,
) {
    fun sanitized(): QuickColorSettingsSnapshot = copy(
        penColors = sanitizeColors(penColors, DefaultPenColors),
        highlighterColors = sanitizeColors(highlighterColors, DefaultHighlighterColors),
        lastPenIndex = lastPenIndex?.takeIf(::isValidIndex),
        lastHighlighterIndex = lastHighlighterIndex?.takeIf(::isValidIndex),
    )

    fun colors(family: QuickColorFamily): List<Int> = when (family) {
        QuickColorFamily.PEN -> penColors
        QuickColorFamily.HIGHLIGHTER -> highlighterColors
    }

    companion object {
        const val ColorCount = 5
        val DefaultPenColors = listOf(
            0xFF1F1F1F.toInt(),
            0xFFD32F2F.toInt(),
            0xFF1976D2.toInt(),
            0xFF388E3C.toInt(),
            0xFF7B1FA2.toInt(),
        )
        val DefaultHighlighterColors = listOf(
            0xFFFFF176.toInt(),
            0xFFF48FB1.toInt(),
            0xFFA5D6A7.toInt(),
            0xFF81D4FA.toInt(),
            0xFFFFCC80.toInt(),
        )

        private fun sanitizeColors(colors: List<Int>, defaults: List<Int>): List<Int> =
            (colors.take(ColorCount) + defaults.drop(colors.size.coerceAtMost(ColorCount)))
                .map { color -> color or 0xFF000000.toInt() }

        private fun isValidIndex(index: Int): Boolean = index in 0 until ColorCount
    }
}
