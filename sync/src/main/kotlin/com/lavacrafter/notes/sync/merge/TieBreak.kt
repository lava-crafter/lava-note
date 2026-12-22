// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.merge

/**
 * The fixed rules that decide between two sides when nothing else does. Every replica applies the
 * same rules to the same inputs, so they reach the same answer without talking to each other.
 */
object TieBreak {

    /** Orders device IDs by their UTF-8 bytes, compared unsigned; the same in every language. */
    fun compareDeviceIds(a: String, b: String): Int {
        // Not Arrays.compareUnsigned: Android has it only from API 33.
        val first = a.toByteArray(Charsets.UTF_8)
        val second = b.toByteArray(Charsets.UTF_8)
        for (i in 0 until minOf(first.size, second.size)) {
            val difference = (first[i].toInt() and 0xFF) - (second[i].toInt() and 0xFF)
            if (difference != 0) return difference
        }
        return first.size - second.size
    }

    /**
     * "Newer wins": true when the version made at [firstAtMillis] on [firstDevice] beats the one
     * made at [secondAtMillis] on [secondDevice]. The later time wins; at the same time the greater
     * device ID wins. Equal inputs return true, so callers that need a strict answer for two
     * identical versions must compare the contents themselves.
     */
    fun firstWins(firstAtMillis: Long, firstDevice: String, secondAtMillis: Long, secondDevice: String): Boolean =
        when {
            firstAtMillis != secondAtMillis -> firstAtMillis > secondAtMillis
            else -> compareDeviceIds(firstDevice, secondDevice) >= 0
        }
}
