// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import com.lavacrafter.notes.manager.Stroke
import java.util.Collections
import java.util.WeakHashMap

/**
 * Page models of sessions closed because their note left the workspace, offered to a later
 * session or preview of the same page. Ink native geometry is freed only by finalizers, so
 * reusing it on reopen avoids both a rebuild and a full page of garbage waiting for GC.
 * Callers validate every stroke against stored data before reuse; an entry is never trusted.
 */
internal class RetainedPageModelPool(
    private val maxBytes: () -> Long = ::defaultDocumentMaterializedBytes,
) {
    private data class Key(val noteId: Long, val branchId: String, val pageId: Long)
    private class Entry(val strokes: List<Stroke>, val bytes: Long)

    // Access order, so the eldest entry is the least recently retained or used.
    private val entries = LinkedHashMap<Key, Entry>(16, 0.75f, true)
    private var bytes = 0L

    init { pools += this }

    @Synchronized
    fun retain(noteId: Long, branchId: String, pages: Collection<DocumentPageSnapshot>) {
        val limit = maxBytes()
        pages.filter { it.strokes.isNotEmpty() }.forEach { page ->
            val entry = Entry(page.strokes, estimatePageBytes(page))
            if (entry.bytes > limit) return@forEach
            entries.put(Key(noteId, branchId, page.pageId), entry)?.let { bytes -= it.bytes }
            bytes += entry.bytes
        }
        val eldest = entries.entries.iterator()
        while (bytes > limit && eldest.hasNext()) {
            bytes -= eldest.next().value.bytes
            eldest.remove()
        }
    }

    /** Moves an entry to a session, which retains it again when it closes. */
    @Synchronized
    fun take(noteId: Long, branchId: String, pageId: Long): List<Stroke>? =
        entries.remove(Key(noteId, branchId, pageId))?.also { bytes -= it.bytes }?.strokes

    @Synchronized
    fun peek(noteId: Long, branchId: String, pageId: Long): List<Stroke>? =
        entries[Key(noteId, branchId, pageId)]?.strokes

    @Synchronized
    fun forget(noteId: Long, branchId: String? = null) {
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val (key, entry) = iterator.next()
            if (key.noteId == noteId && (branchId == null || key.branchId == branchId)) {
                bytes -= entry.bytes
                iterator.remove()
            }
        }
    }

    @Synchronized
    fun trimMemory(level: Int) {
        // ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW (10) and every hidden/background level.
        if (level >= 10) {
            entries.clear()
            bytes = 0L
        }
    }

    @Synchronized
    fun retainedBytes(): Long = bytes

    companion object {
        // Weak: a repository and its pool must not outlive the Activity container that owns them.
        private val pools: MutableSet<RetainedPageModelPool> =
            Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))

        fun dispatchTrimMemory(level: Int) {
            val snapshot = synchronized(pools) { pools.toList() }
            snapshot.forEach { it.trimMemory(level) }
        }
    }
}
