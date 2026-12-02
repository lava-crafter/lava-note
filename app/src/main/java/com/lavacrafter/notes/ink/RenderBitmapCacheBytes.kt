// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import java.util.IdentityHashMap

/** Cache-lock-owned byte index: aliases cost once, including externally recycled entries. */
internal class RenderBitmapCacheBytes {
    private class Entry(val bytes: Long, var references: Int = 1)
    private val entries = IdentityHashMap<Bitmap, Entry>()

    fun add(bitmap: Bitmap?): Long {
        if (bitmap == null) return 0L
        entries[bitmap]?.let { it.references++; return 0L }
        val bytes = maxOf(bitmap.allocationByteCount.toLong(), bitmap.byteCount.toLong())
        entries[bitmap] = Entry(bytes)
        return bytes
    }

    fun remove(bitmap: Bitmap?): Long {
        if (bitmap == null) return 0L
        val entry = checkNotNull(entries[bitmap])
        if (--entry.references > 0) return 0L
        entries.remove(bitmap)
        return entry.bytes
    }

    fun replacementDelta(old: Bitmap?, incoming: Bitmap?): Long {
        if (old === incoming) return 0L
        val removed = old?.let { entries[it]?.takeIf { it.references == 1 }?.bytes } ?: 0L
        val added = if (incoming == null || entries.containsKey(incoming)) 0L
        else maxOf(incoming.allocationByteCount.toLong(), incoming.byteCount.toLong())
        return added - removed
    }
}
