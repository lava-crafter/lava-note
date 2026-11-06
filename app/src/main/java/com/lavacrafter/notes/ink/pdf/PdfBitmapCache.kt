package com.lavacrafter.notes.ink.pdf

import com.lavacrafter.notes.ink.RenderBitmapCacheBytes
import java.util.LinkedHashMap

internal enum class PdfCacheAdmission {
    ADMITTED,
    TOO_LARGE,
    PROTECTED_NO_SPACE,
}

internal open class PdfBitmapCache<K : PdfRasterKey>(
    val budgetBytes: Long,
    private val recycleGuard: PdfBitmapRecycleGuard,
    private val preferGuardVictims: Boolean,
    private val onEntryRemoved: (PdfBitmapSnapshot<K>) -> Unit = {},
) {
    init {
        require(budgetBytes > 0L) { "Cache budget must be positive" }
    }

    private val lock = Any()
    private val entries = LinkedHashMap<K, PdfBitmapSnapshot<K>>(16, 0.75f, true)
    // Bounded resident metadata, not an ever-growing list of visited buckets/grids.
    private val byPage = mutableMapOf<PdfPageIdentity, MutableMap<K, PdfBitmapSnapshot<K>>>()
    private var residentBytes = 0L
    private val physicalBytes = RenderBitmapCacheBytes()
    private var cacheHitCount = 0L
    private var cacheMissCount = 0L
    private var evictionCount = 0L
    private var protectedEvictionAttemptCount = 0L

    fun get(key: K): PdfBitmapSnapshot<K>? {
        var removed: PdfBitmapSnapshot<K>? = null
        val result = synchronized(lock) {
            val snapshot = entries[key] ?: run {
                cacheMissCount += 1L
                return@synchronized null
            }
            if (snapshot.bitmap.isRecycled) {
                removeLocked(key)
                residentBytes -= physicalBytes.remove(snapshot.bitmap)
                cacheMissCount += 1L
                removed = snapshot
                null
            } else {
                cacheHitCount += 1L
                snapshot
            }
        }
        removed?.let { onEntryRemoved(it); recycleGuard.release(it.bitmap) }
        return result
    }

    fun contains(key: K): Boolean = get(key) != null

    /** Measurement only: residency without touching LRU order or hit/miss counts. */
    fun peek(key: K): Boolean = synchronized(lock) { entries.containsKey(key) }

    fun put(
        snapshot: PdfBitmapSnapshot<K>,
        protectedKeys: Set<K>,
        guardKeys: Set<K> = emptySet(),
        maxResidentBytes: Long = budgetBytes,
    ): PdfCacheAdmission {
        if (snapshot.bitmap.isRecycled) return PdfCacheAdmission.TOO_LARGE
        val incomingBytes = snapshot.allocationBytes
        val residentLimit = maxResidentBytes.coerceAtLeast(budgetBytes)
        if (incomingBytes > budgetBytes) return PdfCacheAdmission.TOO_LARGE
        val retired = ArrayList<PdfBitmapSnapshot<K>>()
        val result = synchronized(lock) {
            // Reference first: a recycled/retiring output must fail before any index changes.
            if (!recycleGuard.tryRetain(snapshot.bitmap)) return@synchronized PdfCacheAdmission.TOO_LARGE
            val existing = entries[snapshot.key]
            var projectedBytes = residentBytes + physicalBytes.replacementDelta(existing?.bitmap, snapshot.bitmap)
            while (projectedBytes > residentLimit || (existing == null && entries.size >= 4_096)) {
                val victim = selectVictimLocked(snapshot.key, protectedKeys, guardKeys)
                if (victim == null) {
                    protectedEvictionAttemptCount += 1L
                    recycleGuard.dropAdmissionReference(snapshot.bitmap)
                    return@synchronized PdfCacheAdmission.PROTECTED_NO_SPACE
                }
                removeLocked(victim.key)
                residentBytes -= physicalBytes.remove(victim.bitmap)
                projectedBytes = residentBytes + physicalBytes.replacementDelta(existing?.bitmap, snapshot.bitmap)
                evictionCount += 1L
                retired += victim
            }
            removeLocked(snapshot.key)?.let { replaced ->
                residentBytes -= physicalBytes.remove(replaced.bitmap)
                retired += replaced
            }
            entries[snapshot.key] = snapshot
            byPage.getOrPut(snapshot.key.identity) { linkedMapOf() }[snapshot.key] = snapshot
            residentBytes += physicalBytes.add(snapshot.bitmap)
            PdfCacheAdmission.ADMITTED
        }
        retired.forEach { removed ->
            onEntryRemoved(removed)
            recycleGuard.release(removed.bitmap)
        }
        return result
    }

    fun evictGuard(guardKeys: Set<K>, protectedKeys: Set<K>): Int =
        evictMatching(protectedKeys) { it in guardKeys }

    fun evictUnprotected(protectedKeys: Set<K>): Int = evictMatching(protectedKeys) { true }

    fun trimToBytes(targetBytes: Long, protectedKeys: Set<K>): Int {
        val retired = ArrayList<PdfBitmapSnapshot<K>>()
        val removed = synchronized(lock) {
            var count = 0
            while (residentBytes > targetBytes.coerceAtLeast(0L)) {
                val victim = entries.entries.firstOrNull { it.key !in protectedKeys }?.value ?: break
                removeLocked(victim.key)
                residentBytes -= physicalBytes.remove(victim.bitmap)
                evictionCount += 1L
                count += 1
                retired += victim
            }
            count
        }
        retired.forEach { removed ->
            onEntryRemoved(removed)
            recycleGuard.release(removed.bitmap)
        }
        return removed
    }

    fun invalidate(predicate: (K) -> Boolean): Int {
        val retired = ArrayList<PdfBitmapSnapshot<K>>()
        val removed = synchronized(lock) {
            val victims = entries.entries.filter { predicate(it.key) }.map { it.value }
            victims.forEach { victim ->
                removeLocked(victim.key)
                residentBytes -= physicalBytes.remove(victim.bitmap)
                evictionCount += 1L
                retired += victim
            }
            victims.size
        }
        retired.forEach { removed ->
            onEntryRemoved(removed)
            recycleGuard.release(removed.bitmap)
        }
        return removed
    }

    fun clear(): Int = invalidate { true }

    fun invalidateGeometry(identity: PdfPageIdentity, pageRect: PdfPageTileRect) {
        val invalid = synchronized(lock) {
            byPage[identity].orEmpty().values.filter { it.pageRect != pageRect }.mapTo(hashSetOf()) { it.key }
        }
        invalidate { it in invalid }
    }

    /** Exact source and page geometry, with region matching independent of bucket/grid. */
    fun intersecting(identity: PdfPageIdentity, revision: PdfSourceRevision,
                     pageRect: PdfPageTileRect, region: PdfPageTileRect): List<PdfBitmapSnapshot<K>> = synchronized(lock) {
        byPage[identity].orEmpty().values.filter { snapshot ->
            snapshot.key.sourceRevision == revision && snapshot.pageRect == pageRect &&
                !snapshot.bitmap.isRecycled && (snapshot.key as? PdfHighTileKey)?.let { key ->
                    PdfTilePlanner.tileRect(pageRect, key)?.let { rect ->
                        rect.left < region.right && rect.right > region.left &&
                            rect.top < region.bottom && rect.bottom > region.top
                    }
                } == true
        }
    }

    private fun removeLocked(key: K): PdfBitmapSnapshot<K>? {
        val removed = entries.remove(key) ?: return null
        byPage[key.identity]?.let { page ->
            page.remove(key)
            if (page.isEmpty()) byPage.remove(key.identity)
        }
        return removed
    }

    fun entryCount(): Int = synchronized(lock) { entries.size }
    fun residentBytes(): Long = synchronized(lock) { residentBytes }
    fun evictionCount(): Long = synchronized(lock) { evictionCount }
    fun cacheHitCount(): Long = synchronized(lock) { cacheHitCount }
    fun cacheMissCount(): Long = synchronized(lock) { cacheMissCount }
    fun protectedEvictionAttemptCount(): Long = synchronized(lock) { protectedEvictionAttemptCount }

    private fun evictMatching(protectedKeys: Set<K>, predicate: (K) -> Boolean): Int {
        val retired = ArrayList<PdfBitmapSnapshot<K>>()
        val removed = synchronized(lock) {
            val victims = entries.entries
                .filter { it.key !in protectedKeys && predicate(it.key) }
                .map { it.value }
            victims.forEach { victim ->
                removeLocked(victim.key)
                residentBytes -= physicalBytes.remove(victim.bitmap)
                evictionCount += 1L
                retired += victim
            }
            victims.size
        }
        retired.forEach { removed ->
            onEntryRemoved(removed)
            recycleGuard.release(removed.bitmap)
        }
        return removed
    }

    private fun selectVictimLocked(
        incomingKey: K,
        protectedKeys: Set<K>,
        guardKeys: Set<K>,
    ): PdfBitmapSnapshot<K>? {
        if (preferGuardVictims) {
            entries.entries.firstOrNull {
                it.key != incomingKey && it.key !in protectedKeys && it.key in guardKeys
            }?.let { return it.value }
        }
        return entries.entries.firstOrNull {
            it.key != incomingKey && it.key !in protectedKeys
        }?.value
    }
}

internal class PdfBaseCache(
    budgetBytes: Long,
    recycleGuard: PdfBitmapRecycleGuard,
    onEntryRemoved: (PdfBitmapSnapshot<PdfBaseKey>) -> Unit = {},
) : PdfBitmapCache<PdfBaseKey>(budgetBytes, recycleGuard, preferGuardVictims = false, onEntryRemoved)

internal class PdfHighTileCache(
    budgetBytes: Long,
    recycleGuard: PdfBitmapRecycleGuard,
    onEntryRemoved: (PdfBitmapSnapshot<PdfHighTileKey>) -> Unit = {},
) : PdfBitmapCache<PdfHighTileKey>(budgetBytes, recycleGuard, preferGuardVictims = true, onEntryRemoved)
