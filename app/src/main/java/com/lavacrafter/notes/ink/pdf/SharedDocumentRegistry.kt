// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

/**
 * Process-scoped, reference-counted documents keyed by source identity.
 *
 * Panes showing the same PDF revision share one open document (and therefore one set of
 * Pdfium-retained native pages) instead of each re-parsing the same pages. A document is
 * closed only when its last lease is released; [closeHandle] runs outside the registry lock
 * so it may wait for an in-flight render holding the document's own lock.
 */
internal class SharedDocumentRegistry<K : Any, H : Any>(
    private val closeHandle: (H) -> Unit,
) {
    private class Entry<H : Any>(val handle: H, var leases: Int)

    private val lock = Any()
    private val entries = HashMap<K, Entry<H>>()

    inner class Lease internal constructor(val key: K, val handle: H) {
        private var released = false

        /** Idempotent; closes the shared document when this was the last lease. */
        fun release() {
            val toClose = synchronized(lock) {
                if (released) return
                released = true
                val entry = entries[key]
                check(entry != null && entry.handle === handle) { "lease outlived its registry entry" }
                entry.leases -= 1
                if (entry.leases == 0) {
                    entries.remove(key)
                    handle
                } else {
                    null
                }
            }
            toClose?.let(closeHandle)
        }
    }

    /**
     * Returns a new lease on the shared document for [key], opening it with [open] when no
     * live document exists. [open] runs under the registry lock so concurrent panes cannot
     * open duplicates; it returns null on failure and no entry is created.
     */
    fun acquire(key: K, open: () -> H?): Lease? = synchronized(lock) {
        com.lavacrafter.notes.performance.StartupStateObservation.observer?.event("pdf-lease-acquire")
        val existing = entries[key]
        if (existing != null) {
            existing.leases += 1
            Lease(key, existing.handle)
        } else {
            val handle = open() ?: return@synchronized null
            entries[key] = Entry(handle, 1)
            Lease(key, handle)
        }
    }

    fun openDocumentCount(): Int = synchronized(lock) { entries.size }

    fun totalLeaseCount(): Int = synchronized(lock) { entries.values.sumOf { it.leases } }

    fun leaseCount(key: K): Int = synchronized(lock) { entries[key]?.leases ?: 0 }
}
