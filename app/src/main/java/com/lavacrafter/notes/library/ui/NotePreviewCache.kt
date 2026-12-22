// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.os.Build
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
     * About 20 A4 previews of 3 MB: two to three screens of a phone's or tablet's grid. From Android 8 the
     * pixels are not on the Java heap, and its limit only tells how much memory the device gives an app;
     * before, they are, and take a smaller share of it.
     */
    private val maxBytes = run {
        val heapShare = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) 4 else 8
        (Runtime.getRuntime().maxMemory() / heapShare).coerceAtMost(64L * 1024 * 1024).toInt()
    }

    private val entries = object : LruCache<Pair<String, Long?>, Entry>(maxBytes) {
        override fun sizeOf(key: Pair<String, Long?>, value: Entry): Int = value.bitmap.allocationByteCount
    }

    /** Lets the previews go when memory is short; the ones on screen stay until they leave it. */
    fun trimMemory(level: Int) {
        val runningLow = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        if (runningLow || level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) entries.evictAll()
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
