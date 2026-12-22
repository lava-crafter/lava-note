// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.model

/** Orders byte arrays by their bytes, taken as unsigned. Android has `Arrays.compareUnsigned` only from API 33. */
internal fun compareUnsigned(first: ByteArray, second: ByteArray): Int {
    for (i in 0 until minOf(first.size, second.size)) {
        val difference = (first[i].toInt() and 0xFF) - (second[i].toInt() and 0xFF)
        if (difference != 0) return difference
    }
    return first.size - second.size
}
