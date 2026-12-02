// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.manager

import com.lavacrafter.notes.model.Brush

/** Thread-confined, synchronous load scratch. Never a cross-page/session cache. */
internal class RebuildBrushMemo<T>(private val capacity: Int = 16) {
    init { require(capacity > 0) }
    private val values = linkedMapOf<Brush, T>()
    fun getOrCreate(brush: Brush, create: (Brush) -> T): T {
        if (values.containsKey(brush)) return values.getValue(brush)
        val value = create(brush)
        if (values.size == capacity) values.remove(values.keys.first())
        values[brush] = value
        return value
    }
    fun clear() = values.clear()
}
