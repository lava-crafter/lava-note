package com.lavacrafter.notes.ink.history

import com.lavacrafter.notes.ink.RenderBitmapCacheBytes

internal enum class HistoryCacheAdmission {
    ADMITTED,
    TOO_LARGE,
    PROTECTED_NO_SPACE,
}

/** Byte-accounted LRU cache. Empty snapshots are retained as zero-byte readiness markers. */
internal class HistoryBitmapCache<K : HistoryRasterKey>(
    val budgetBytes: Long,
    private val recycleGuard: HistoryBitmapRecycleGuard,
    private val preferGuardVictims: Boolean,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val onEntryRemoved: (HistoryBitmapSnapshot<K>) -> Unit = {},
) {
    private companion object {
        const val DEFAULT_MAX_ENTRIES = 4_096
    }

    init {
        require(budgetBytes > 0L) { "History cache budget must be positive" }
        require(maxEntries > 0) { "History cache entry limit must be positive" }
    }

    private val lock = Any()
    private val entries = LinkedHashMap<K, HistoryBitmapSnapshot<K>>(16, 0.75f, true)
    private var residentBytes = 0L
    private val physicalBytes = RenderBitmapCacheBytes()
    private var hits = 0L
    private var misses = 0L
    private var evictions = 0L
    private var protectedEvictionAttempts = 0L

    fun get(key: K): HistoryBitmapSnapshot<K>? {
        var removed: HistoryBitmapSnapshot<K>? = null
        val result = synchronized(lock) {
            val snapshot = entries[key] ?: run {
                misses += 1L
                return@synchronized null
            }
            if (snapshot.bitmap?.isRecycled == true) {
                entries.remove(key)
                residentBytes -= physicalBytes.remove(snapshot.bitmap)
                misses += 1L
                removed = snapshot
                null
            } else {
                hits += 1L
                snapshot
            }
        }
        removed?.let { onEntryRemoved(it); it.bitmap?.let(recycleGuard::release) }
        return result
    }

    fun contains(key: K): Boolean = get(key) != null

    fun put(
        snapshot: HistoryBitmapSnapshot<K>,
        protectedKeys: Set<K>,
        guardKeys: Set<K> = emptySet(),
        maxResidentBytes: Long = budgetBytes,
    ): HistoryCacheAdmission {
        val residentLimit = maxResidentBytes.coerceAtLeast(budgetBytes)
        if (snapshot.bitmap?.isRecycled == true || snapshot.allocationBytes > residentLimit) {
            return HistoryCacheAdmission.TOO_LARGE
        }
        val retired = ArrayList<HistoryBitmapSnapshot<K>>()
        val result = synchronized(lock) {
            val existing = entries[snapshot.key]
            var projected = residentBytes + physicalBytes.replacementDelta(existing?.bitmap, snapshot.bitmap)
            while (projected > residentLimit) {
                val victim = selectVictimLocked(snapshot.key, protectedKeys, guardKeys)
                if (victim == null) {
                    protectedEvictionAttempts += 1L
                    return@synchronized HistoryCacheAdmission.PROTECTED_NO_SPACE
                }
                entries.remove(victim.key)
                residentBytes -= physicalBytes.remove(victim.bitmap)
                projected = residentBytes + physicalBytes.replacementDelta(existing?.bitmap, snapshot.bitmap)
                retired += victim
                evictions += 1L
            }
            val replacingExisting = existing != null
            while (entries.size - (if (replacingExisting) 1 else 0) + 1 > maxEntries) {
                val victim = selectVictimLocked(snapshot.key, protectedKeys, guardKeys)
                if (victim == null) {
                    protectedEvictionAttempts += 1L
                    return@synchronized HistoryCacheAdmission.PROTECTED_NO_SPACE
                }
                entries.remove(victim.key)
                residentBytes -= physicalBytes.remove(victim.bitmap)
                retired += victim
                evictions += 1L
            }
            entries.remove(snapshot.key)?.let { replaced ->
                residentBytes -= physicalBytes.remove(replaced.bitmap)
                retired += replaced
            }
            entries[snapshot.key] = snapshot
            residentBytes += physicalBytes.add(snapshot.bitmap)
            snapshot.bitmap?.let(recycleGuard::retain)
            HistoryCacheAdmission.ADMITTED
        }
        retired.forEach { removed ->
            onEntryRemoved(removed)
            removed.bitmap?.let(recycleGuard::release)
        }
        return result
    }

    fun invalidate(predicate: (K) -> Boolean): Int {
        val retired = ArrayList<HistoryBitmapSnapshot<K>>()
        val count = synchronized(lock) {
            val victims = entries.entries.filter { predicate(it.key) }.map { it.value }
            victims.forEach { snapshot ->
                entries.remove(snapshot.key)
                residentBytes -= physicalBytes.remove(snapshot.bitmap)
                retired += snapshot
                evictions += 1L
            }
            victims.size
        }
        retired.forEach { removed ->
            onEntryRemoved(removed)
            removed.bitmap?.let(recycleGuard::release)
        }
        return count
    }

    /** Moves immutable bitmap ownership to an equivalent logical key without copying or recycling. */
    fun rekey(
        oldKey: K,
        newKey: K,
        transform: (HistoryBitmapSnapshot<K>) -> HistoryBitmapSnapshot<K>,
    ): Boolean {
        val retired = ArrayList<HistoryBitmapSnapshot<K>>()
        val moved = synchronized(lock) {
            if (oldKey == newKey) return@synchronized entries.containsKey(oldKey)
            val source = entries[oldKey] ?: return@synchronized false
            val replacement = transform(source)
            require(replacement.key == newKey) { "Rekeyed history snapshot must use the target key" }
            require(replacement.bitmap === source.bitmap) { "Rekeyed history snapshot must preserve its bitmap" }
            entries.remove(oldKey)
            entries.remove(newKey)?.let { existing ->
                residentBytes -= physicalBytes.remove(existing.bitmap)
                retired += existing
            }
            entries[newKey] = replacement
            true
        }
        retired.forEach { removed ->
            onEntryRemoved(removed)
            removed.bitmap?.let(recycleGuard::release)
        }
        return moved
    }

    fun trimToBytes(targetBytes: Long, protectedKeys: Set<K>, guardKeys: Set<K> = emptySet()): Int {
        val retired = ArrayList<HistoryBitmapSnapshot<K>>()
        val count = synchronized(lock) {
            var removed = 0
            while (residentBytes > targetBytes.coerceAtLeast(0L)) {
                val victim = selectVictimLocked(null, protectedKeys, guardKeys) ?: break
                entries.remove(victim.key)
                residentBytes -= physicalBytes.remove(victim.bitmap)
                retired += victim
                evictions += 1L
                removed += 1
            }
            removed
        }
        retired.forEach { removed ->
            onEntryRemoved(removed)
            removed.bitmap?.let(recycleGuard::release)
        }
        return count
    }

    fun clear(): Int = invalidate { true }
    fun keys(): Set<K> = synchronized(lock) { entries.keys.toSet() }
    fun entryCount(): Int = synchronized(lock) { entries.size }
    fun residentBytes(): Long = synchronized(lock) { residentBytes }
    fun residentBytes(keys: Set<K>): Long = synchronized(lock) {
        val bitmaps = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<android.graphics.Bitmap, Boolean>())
        keys.sumOf { key ->
            entries[key]?.let { snapshot ->
                if (snapshot.bitmap != null && bitmaps.add(snapshot.bitmap)) snapshot.allocationBytes else 0L
            } ?: 0L
        }
    }
    fun hitCount(): Long = synchronized(lock) { hits }
    fun missCount(): Long = synchronized(lock) { misses }
    fun evictionCount(): Long = synchronized(lock) { evictions }
    fun protectedEvictionAttemptCount(): Long = synchronized(lock) { protectedEvictionAttempts }

    private fun selectVictimLocked(
        incomingKey: K?,
        protectedKeys: Set<K>,
        guardKeys: Set<K>,
    ): HistoryBitmapSnapshot<K>? {
        val candidates = entries.entries.asSequence()
            .filter { (key, _) -> key != incomingKey && key !in protectedKeys }
        return if (preferGuardVictims) {
            candidates.firstOrNull { it.key in guardKeys }?.value
                ?: entries.entries.firstOrNull { (key, _) -> key != incomingKey && key !in protectedKeys }?.value
        } else {
            candidates.firstOrNull()?.value
        }
    }
}
