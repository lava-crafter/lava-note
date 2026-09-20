package com.lavacrafter.notes.ink.pdf

import android.graphics.Bitmap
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
    private var residentBytes = 0L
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
                entries.remove(key)
                residentBytes = (residentBytes - snapshot.allocationBytes).coerceAtLeast(0L)
                cacheMissCount += 1L
                removed = snapshot
                null
            } else {
                cacheHitCount += 1L
                snapshot
            }
        }
        removed?.let(onEntryRemoved)
        return result
    }

    fun contains(key: K): Boolean = get(key) != null

    fun put(
        snapshot: PdfBitmapSnapshot<K>,
        protectedKeys: Set<K>,
        guardKeys: Set<K> = emptySet(),
    ): PdfCacheAdmission {
        if (snapshot.bitmap.isRecycled) return PdfCacheAdmission.TOO_LARGE
        val incomingBytes = snapshot.allocationBytes
        if (incomingBytes > budgetBytes) return PdfCacheAdmission.TOO_LARGE
        val retired = ArrayList<PdfBitmapSnapshot<K>>()
        val result = synchronized(lock) {
            val existing = entries[snapshot.key]
            var projectedBytes = residentBytes - (existing?.allocationBytes ?: 0L) + incomingBytes
            while (projectedBytes > budgetBytes) {
                val victim = selectVictimLocked(snapshot.key, protectedKeys, guardKeys)
                if (victim == null) {
                    protectedEvictionAttemptCount += 1L
                    return@synchronized PdfCacheAdmission.PROTECTED_NO_SPACE
                }
                entries.remove(victim.key)
                val victimBytes = victim.allocationBytes
                residentBytes = (residentBytes - victimBytes).coerceAtLeast(0L)
                projectedBytes -= victimBytes
                evictionCount += 1L
                retired += victim
            }
            entries.remove(snapshot.key)?.let { replaced ->
                residentBytes = (residentBytes - replaced.allocationBytes).coerceAtLeast(0L)
                retired += replaced
            }
            entries[snapshot.key] = snapshot
            residentBytes += incomingBytes
            PdfCacheAdmission.ADMITTED
        }
        retired.forEach { removed ->
            onEntryRemoved(removed)
            if (removed.bitmap !== snapshot.bitmap) recycleGuard.retire(removed.bitmap)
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
                entries.remove(victim.key)
                residentBytes = (residentBytes - victim.allocationBytes).coerceAtLeast(0L)
                evictionCount += 1L
                count += 1
                retired += victim
            }
            count
        }
        retired.forEach { removed ->
            onEntryRemoved(removed)
            recycleGuard.retire(removed.bitmap)
        }
        return removed
    }

    fun invalidate(predicate: (K) -> Boolean): Int {
        val retired = ArrayList<PdfBitmapSnapshot<K>>()
        val removed = synchronized(lock) {
            val victims = entries.entries.filter { predicate(it.key) }.map { it.value }
            victims.forEach { victim ->
                entries.remove(victim.key)
                residentBytes = (residentBytes - victim.allocationBytes).coerceAtLeast(0L)
                evictionCount += 1L
                retired += victim
            }
            victims.size
        }
        retired.forEach { removed ->
            onEntryRemoved(removed)
            recycleGuard.retire(removed.bitmap)
        }
        return removed
    }

    fun clear(): Int = invalidate { true }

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
                entries.remove(victim.key)
                residentBytes = (residentBytes - victim.allocationBytes).coerceAtLeast(0L)
                evictionCount += 1L
                retired += victim
            }
            victims.size
        }
        retired.forEach { removed ->
            onEntryRemoved(removed)
            recycleGuard.retire(removed.bitmap)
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
