package com.lavacrafter.notes.ink

import android.graphics.Bitmap

/** Cache value types and eviction bookkeeping for [TiledInkHistoryRenderer]. */
internal data class TileKey(val fallbackKey: TileFallbackKey)

internal data class TileReuseContextKey(
    val hiddenStrokeIdsHash: Int,
    val drawingDataIdentityHash: Int,
)

internal data class TileFallbackKey(
    val reuseContextKey: TileReuseContextKey,
    val pageId: Long,
    val scaleBucketBits: Int,
    val tileX: Int,
    val tileY: Int,
    val tileDocWidthBits: Int,
    val tileDocHeightBits: Int,
)

internal data class TileSnapshot(
    val bitmap: Bitmap,
    val renderedStrokeIds: Set<Int>,
    val contentRevision: Long,
    val coreDocumentRect: android.graphics.RectF,
    val renderDocumentRect: android.graphics.RectF,
    val scaleBucket: Float,
    val pageId: Long,
    val tileX: Int,
    val tileY: Int,
    val reuseContextKey: TileReuseContextKey,
)

internal data class CacheEntry(
    val snapshot: TileSnapshot,
    val tier: TiledInkHistoryRenderer.HistoryPrefetchTier,
)

/**
 * Access-order cache whose owner supplies rendering-specific protection and release callbacks.
 * Keeping those callbacks outside this class preserves the renderer's synchronization and bitmap
 * lifetime semantics while making eviction and replacement bookkeeping independently testable.
 */
internal class PriorityTileSnapshotCache(
    private val maxSizeKb: Int,
    private val onEntryRemoved: (Boolean, String, TileKey, CacheEntry, CacheEntry?) -> Unit,
    private val isProtected: (TileKey, CacheEntry) -> Boolean,
    private val protectsSamePageFallbackFloor: (CacheEntry, Pair<Int, Int>) -> Boolean,
) {
    private val entries = LinkedHashMap<TileKey, CacheEntry>(0, 0.75f, true)
    private var currentSizeKb = 0

    fun size(): Int = currentSizeKb
    fun maxSize(): Int = maxSizeKb
    fun get(key: TileKey): TileSnapshot? = entries[key]?.snapshot

    fun remove(key: TileKey, reason: String): TileSnapshot? {
        val entry = entries.remove(key) ?: return null
        currentSizeKb -= snapshotSizeKb(entry.snapshot)
        onEntryRemoved(true, reason, key, entry, null)
        return entry.snapshot
    }

    fun put(key: TileKey, snapshot: TileSnapshot, tier: TiledInkHistoryRenderer.HistoryPrefetchTier): TileSnapshot? {
        val newEntry = CacheEntry(snapshot, tier)
        val oldEntry = entries.put(key, newEntry)
        if (oldEntry != null) {
            currentSizeKb -= snapshotSizeKb(oldEntry.snapshot)
            onEntryRemoved(false, "replace", key, oldEntry, newEntry)
        }
        currentSizeKb += snapshotSizeKb(snapshot)
        trimToSize(maxSizeKb, "put")
        return oldEntry?.snapshot
    }

    fun snapshot(): Map<TileKey, TileSnapshot> = entries.mapValues { it.value.snapshot }
    fun tierSnapshot(): Map<TileKey, TiledInkHistoryRenderer.HistoryPrefetchTier> = entries.mapValues { it.value.tier }

    fun demoteStaleVisibleHigh(isCurrentVisible: (TileKey, CacheEntry) -> Boolean): Int {
        var demotedCount = 0
        for ((key, entry) in entries.toList()) {
            if (entry.tier != TiledInkHistoryRenderer.HistoryPrefetchTier.VisibleHigh || isCurrentVisible(key, entry)) continue
            entries[key] = entry.copy(tier = TiledInkHistoryRenderer.HistoryPrefetchTier.NearbyHigh)
            demotedCount += 1
        }
        return demotedCount
    }

    fun evictAll() {
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val (key, entry) = iterator.next()
            iterator.remove()
            currentSizeKb -= snapshotSizeKb(entry.snapshot)
            onEntryRemoved(true, "evictAll", key, entry, null)
        }
        currentSizeKb = 0
    }

    fun trimToSize(targetSizeKb: Int, reason: String = "trimToSize") {
        val safeTarget = targetSizeKb.coerceAtLeast(0)
        while (currentSizeKb > safeTarget && entries.isNotEmpty()) {
            val victim = selectEvictionVictim() ?: break
            val entry = entries.remove(victim) ?: break
            currentSizeKb -= snapshotSizeKb(entry.snapshot)
            onEntryRemoved(true, reason, victim, entry, null)
        }
    }

    private fun selectEvictionVictim(): TileKey? =
        selectEvictionVictim(true) ?: selectEvictionVictim(false)

    private fun selectEvictionVictim(protectSamePageFallbackFloor: Boolean): TileKey? {
        var victimKey: TileKey? = null
        var victimTierRank = Int.MAX_VALUE
        val fallbackStats = if (protectSamePageFallbackFloor) samePageFallbackStats() else 0 to 0
        for ((key, entry) in entries) {
            if (isProtected(key, entry)) continue
            if (protectSamePageFallbackFloor && protectsSamePageFallbackFloor(entry, fallbackStats)) continue
            val rank = entry.tier.evictionRank
            if (rank < victimTierRank) {
                victimKey = key
                victimTierRank = rank
                if (rank == TiledInkHistoryRenderer.HistoryPrefetchTier.FarLow.evictionRank) break
            }
        }
        return victimKey
    }

    private fun samePageFallbackStats(): Pair<Int, Int> {
        var count = 0
        var sizeKb = 0
        entries.values.forEach { entry ->
            if (entry.tier == TiledInkHistoryRenderer.HistoryPrefetchTier.SamePageFallback) {
                count += 1
                sizeKb += snapshotSizeKb(entry.snapshot)
            }
        }
        return count to sizeKb
    }

    private fun snapshotSizeKb(snapshot: TileSnapshot): Int =
        (snapshot.bitmap.allocationByteCount / 1024).coerceAtLeast(1)
}
