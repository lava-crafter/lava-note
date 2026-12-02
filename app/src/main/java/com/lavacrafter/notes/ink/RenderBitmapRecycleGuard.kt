// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import com.lavacrafter.notes.performance.RenderAllocationProbe
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Physical lifetime, independent of cache keys. Callbacks run only after recycle, outside the lock. */
internal open class RenderBitmapRecycleGuard {
    private class Lifetime {
        var references = 0
        var retiring = false
        /** Ever held by a cache, hence possibly referenced by an active draw pass. */
        var published = false
        var lease: RenderMemoryAllocator.Lease? = null
        var onRetired: (() -> Unit)? = null
        val callbacks = ArrayList<() -> Unit>()
    }

    private val lock = Any()
    private val lifetimes = IdentityHashMap<Bitmap, Lifetime>()
    private var activeDrawPasses = 0

    fun acquireDrawPass(): RenderBitmapDrawPass {
        synchronized(lock) { activeDrawPasses++ }
        return RenderBitmapDrawPass(::releaseDrawPass)
    }

    fun retain(bitmap: Bitmap) = synchronized(lock) {
        check(!bitmap.isRecycled) { "Cannot retain a recycled bitmap" }
        val lifetime = lifetimes.getOrPut(bitmap) { Lifetime() }
        check(!lifetime.retiring) { "Cannot resurrect a retiring bitmap" }
        lifetime.references++
        lifetime.published = true
    }

    /** Cache admission reference taken before index mutation; false for recycled or retiring output. */
    fun tryRetain(bitmap: Bitmap): Boolean = synchronized(lock) {
        if (bitmap.isRecycled) return@synchronized false
        val lifetime = lifetimes.getOrPut(bitmap) { Lifetime() }
        if (lifetime.retiring) return@synchronized false
        lifetime.references++
        lifetime.published = true
        true
    }

    /** Undo a [tryRetain] whose admission failed; the producer still owns rejected-output retirement. */
    fun dropAdmissionReference(bitmap: Bitmap) = synchronized(lock) {
        val lifetime = checkNotNull(lifetimes[bitmap]) { "Unknown cache bitmap" }
        check(lifetime.references > 0) { "Bitmap cache reference released twice" }
        // Never indexed if this was the only reference: no draw pass can have selected it.
        if (--lifetime.references == 0) lifetime.published = false
    }

    fun release(bitmap: Bitmap) {
        val last = synchronized(lock) {
            val lifetime = checkNotNull(lifetimes[bitmap]) { "Unknown cache bitmap" }
            check(lifetime.references > 0) { "Bitmap cache reference released twice" }
            --lifetime.references == 0
        }
        if (last) retire(bitmap)
    }

    /** Bind accounting once on output handoff, before cache admission or rejection. */
    fun onRecycled(bitmap: Bitmap, callback: () -> Unit) {
        val alreadyRecycled = synchronized(lock) {
            if (bitmap.isRecycled) true else {
                lifetimes.getOrPut(bitmap) { Lifetime() }.callbacks += callback
                false
            }
        }
        if (alreadyRecycled) callback()
    }

    /** Aliases share one physical charge; a redundant output reservation is returned immediately. */
    fun bindLease(
        bitmap: Bitmap,
        consumer: RenderMemoryAllocator.ConsumerHandle,
        lease: RenderMemoryAllocator.Lease,
    ): RenderMemoryAllocator.Lease {
        val existing = synchronized(lock) {
            val lifetime = lifetimes.getOrPut(bitmap) { Lifetime() }
            lifetime.lease?.also { check(it.ownerId == lease.ownerId) } ?: run {
                lifetime.lease = lease
                lifetime.onRetired = { consumer.retireLease(lease) }
                lifetime.callbacks += { consumer.release(lease) }
                lease
            }
        }
        if (existing !== lease) consumer.release(lease)
        return existing
    }

    fun retire(bitmap: Bitmap) = retireInternal(bitmap, unadmittedOutput = false)

    /**
     * Output its producer just rejected for admission. Unless a cache alias ever held it, no draw
     * pass can be reading it, so its charge is returned now rather than at a later draw-pass end,
     * where the release would look like new admission capacity for retrying that same output.
     */
    fun retireUnadmitted(bitmap: Bitmap) = retireInternal(bitmap, unadmittedOutput = true)

    private fun retireInternal(bitmap: Bitmap, unadmittedOutput: Boolean) {
        val (recycleNow, drawable) = synchronized(lock) {
            val lifetime = lifetimes.getOrPut(bitmap) { Lifetime() }
            if (lifetime.references > 0 || lifetime.retiring) return
            lifetime.retiring = true
            lifetime.onRetired?.invoke()
            RenderAllocationProbe.retired(bitmap)
            val drawable = !unadmittedOutput || lifetime.published
            (activeDrawPasses == 0 || bitmap.isRecycled || !drawable) to drawable
        }
        if (recycleNow) recycle(bitmap, ignoreDrawPasses = !drawable)
    }

    fun retiredByteCount(): Long = synchronized(lock) {
        lifetimes.entries.sumOf { (bitmap, lifetime) ->
            if (lifetime.retiring && !bitmap.isRecycled) bitmap.allocationByteCount.toLong() else 0L
        }
    }

    /** Physical cache-resident bytes, deduplicated even across caches sharing this guard. */
    fun residentByteCount(): Long = synchronized(lock) {
        lifetimes.entries.sumOf { (bitmap, lifetime) ->
            if (lifetime.references > 0 && !bitmap.isRecycled)
                maxOf(bitmap.allocationByteCount.toLong(), bitmap.byteCount.toLong()) else 0L
        }
    }

    private fun releaseDrawPass() {
        val retired = synchronized(lock) {
            check(activeDrawPasses > 0)
            activeDrawPasses--
            if (activeDrawPasses == 0) lifetimes.entries.filter { it.value.retiring }.map { it.key }
            else emptyList()
        }
        retired.forEach { recycle(it) }
    }

    private fun recycle(bitmap: Bitmap, ignoreDrawPasses: Boolean = false) {
        val callbacks = synchronized(lock) {
            val lifetime = lifetimes[bitmap] ?: return
            // A pass may have started between selecting retired work and entering recycle.
            if (!ignoreDrawPasses && activeDrawPasses > 0 && !bitmap.isRecycled) return
            if (!bitmap.isRecycled) bitmap.recycle()
            // A failed recycle must keep its charge. Never release in an unconditional finally.
            check(bitmap.isRecycled)
            RenderAllocationProbe.released(bitmap)
            lifetimes.remove(bitmap)
            lifetime.callbacks.toList()
        }
        callbacks.forEach { it() }
    }
}

internal class RenderBitmapDrawPass(private val release: () -> Unit) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    override fun close() {
        if (closed.compareAndSet(false, true)) release()
    }
}
