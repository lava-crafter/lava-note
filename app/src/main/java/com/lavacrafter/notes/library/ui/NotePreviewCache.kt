// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import android.graphics.Bitmap
import android.util.LruCache
import com.lavacrafter.notes.data.decodeNotePreview
import java.io.File

/**
 * Decoded note previews, so a library that is shown again draws them in its first frame instead of
 * a placeholder. Screens share the bitmaps, so nothing recycles them; dropped ones are collected.
 */
internal object NotePreviewCache {
    private class Entry(val bitmap: Bitmap, val modifiedAt: Long)

    /**
     * About 20 A4 previews of 3 MB: two to three screens of a phone's or tablet's grid. The pixels are
     * not on the Java heap; its limit only tells how much memory the device gives an app.
     */
    private val maxBytes = (Runtime.getRuntime().maxMemory() / 4).coerceAtMost(64L * 1024 * 1024).toInt()

    private val entries = object : LruCache<Pair<String, Long?>, Entry>(maxBytes) {
        override fun sizeOf(key: Pair<String, Long?>, value: Entry): Int = value.bitmap.allocationByteCount
    }

    fun get(path: String, revision: Long?): Bitmap? = entries.get(path to revision)?.bitmap

    /**
     * Reads the preview unless the cached one is still that file: a restored library can bring
     * another file with the same path and revision. Call it off the main thread.
     */
    fun load(path: String, revision: Long?): Bitmap? {
        val key = path to revision
        val modifiedAt = File(path).lastModified()
        entries.get(key)?.takeIf { it.modifiedAt == modifiedAt }?.let { return it.bitmap }
        val bitmap = decodeNotePreview(path)
        if (bitmap == null) entries.remove(key) else entries.put(key, Entry(bitmap, modifiedAt))
        return bitmap
    }
}
