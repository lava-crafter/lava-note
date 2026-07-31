package com.lavacrafter.notes.ink

import android.graphics.Bitmap

/** Cache value types and eviction bookkeeping for [TiledInkHistoryRenderer]. */
internal data class TileKey(val fallbackKey: TileFallbackKey)

internal data class TileReuseContextKey(
    val hiddenStrokeIdsHash: Int,
    val drawingDataIdentityHash: Int,
    /** Exact hidden-stroke identity prevents deterministic Set.hashCode collisions. */
    val hiddenStrokeIds: Set<Int> = emptySet(),
    /** Stable document geometry identity; unlike scene generation, this only changes tile layout. */
    val documentWidthBits: Int = 0,
    val documentHeightBits: Int = 0,
    val pageLayoutRenderSignature: Int = 0,
    val canvasGeometrySignature: Int = 0,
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
    val sceneGeneration: Long = 0L,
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

internal data class CacheTrimResult(
    val evictedCount: Int,
    val sizeKbAfter: Int,
    val targetSizeKb: Int,
    val remainingOverBudgetKb: Int,
    val blockedByProtectedEntries: Boolean,
)

internal data class CachePutResult(
    val replacedSnapshot: TileSnapshot?,
    val trimResult: CacheTrimResult,
)

internal data class CacheAdmissionResult(
    val accepted: Boolean,
    val incomingSizeKb: Int,
    val requiredEvictionKb: Int,
    val plannedVictimKeys: List<TileKey>,
)

private data class CacheAdmissionCandidate(
    val key: TileKey,
    val entry: CacheEntry,
    val stale: Boolean,
)

internal object HistoryTileCacheValuePolicy {
    fun evictionRank(
        tier: TiledInkHistoryRenderer.HistoryPrefetchTier,
        interactionHint: HistoryPrefetchInteractionHint,
    ): Int = when (tier) {
        TiledInkHistoryRenderer.HistoryPrefetchTier.DirectionalHigh ->
            if (interactionHint == HistoryPrefetchInteractionHint.PostPanOrFling) 5 else 4
        TiledInkHistoryRenderer.HistoryPrefetchTier.ZoomSafetyHigh ->
            if (interactionHint == HistoryPrefetchInteractionHint.PostZoom) 5 else 4
        else -> tier.evictionRank
    }
}

/**
 * Access-order cache whose owner supplies rendering-specific protection and release callbacks.
 * Keeping those callbacks outside this class preserves the renderer's synchronization and bitmap
 * lifetime semantics while making eviction and replacement bookkeeping independently testable.
 */
internal class PriorityTileSnapshotCache(
    private val maxSizeKb: Int,
    private val onEntryRemoved: (Boolean, String, TileKey, CacheEntry, CacheEntry?) -> Unit,
    private val isProtected: (TileKey, CacheEntry) -> Boolean,
    private val isStale: (TileKey, CacheEntry) -> Boolean,
    private val protectsSamePageFallbackFloor: (CacheEntry, Pair<Int, Int>) -> Boolean,
    private val valueRank: (TiledInkHistoryRenderer.HistoryPrefetchTier) -> Int = { it.evictionRank },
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

    fun admit(
        key: TileKey,
        incomingSizeKb: Int,
        tier: TiledInkHistoryRenderer.HistoryPrefetchTier,
    ): CacheAdmissionResult {
        val safeIncomingSizeKb = incomingSizeKb.coerceAtLeast(1)
        val existingEntry = entries[key]
        val existingSizeKb = existingEntry?.let { snapshotSizeKb(it.snapshot) } ?: 0
        val requiredEvictionKb = (
            currentSizeKb - existingSizeKb + safeIncomingSizeKb - maxSizeKb
            ).coerceAtLeast(0)
        if (requiredEvictionKb == 0) {
            return CacheAdmissionResult(true, safeIncomingSizeKb, 0, emptyList())
        }
        val incomingRank = valueRank(tier)
        val fallbackStats = samePageFallbackStats()
        val candidates = entries.entries
            .asSequence()
            .filter { (candidateKey, entry) -> candidateKey != key && !isProtected(candidateKey, entry) }
            .map { (candidateKey, entry) -> CacheAdmissionCandidate(candidateKey, entry, isStale(candidateKey, entry)) }
            .filter { candidate -> candidate.stale || valueRank(candidate.entry.tier) < incomingRank }
            .filterNot { candidate ->
                !candidate.stale &&
                    valueRank(tier) <= valueRank(TiledInkHistoryRenderer.HistoryPrefetchTier.SamePageFallback) &&
                    protectsSamePageFallbackFloor(candidate.entry, fallbackStats)
            }
            .sortedWith(
                compareBy<CacheAdmissionCandidate> { candidate -> if (candidate.stale) 0 else 1 }
                    .thenBy { candidate -> valueRank(candidate.entry.tier) }
            )
            .toList()
        var reclaimableKb = 0
        val victims = ArrayList<TileKey>()
        for (candidate in candidates) {
            victims += candidate.key
            reclaimableKb += snapshotSizeKb(candidate.entry.snapshot)
            if (reclaimableKb >= requiredEvictionKb) break
        }
        return CacheAdmissionResult(
            accepted = reclaimableKb >= requiredEvictionKb,
            incomingSizeKb = safeIncomingSizeKb,
            requiredEvictionKb = requiredEvictionKb,
            plannedVictimKeys = if (reclaimableKb >= requiredEvictionKb) victims else emptyList(),
        )
    }

    fun put(
        key: TileKey,
        snapshot: TileSnapshot,
        tier: TiledInkHistoryRenderer.HistoryPrefetchTier,
        admission: CacheAdmissionResult? = null,
        trimToBudget: Boolean = true,
    ): CachePutResult {
        require(admission?.accepted != false) { "Rejected cache admission cannot be inserted" }
        admission?.plannedVictimKeys?.forEach { victimKey ->
            val victimEntry = entries.remove(victimKey) ?: return@forEach
            currentSizeKb -= snapshotSizeKb(victimEntry.snapshot)
            onEntryRemoved(true, "admission", victimKey, victimEntry, null)
        }
        val newEntry = CacheEntry(snapshot, tier)
        val oldEntry = entries.put(key, newEntry)
        if (oldEntry != null) {
            currentSizeKb -= snapshotSizeKb(oldEntry.snapshot)
            onEntryRemoved(false, "replace", key, oldEntry, newEntry)
        }
        currentSizeKb += snapshotSizeKb(snapshot)
        return CachePutResult(
            replacedSnapshot = oldEntry?.snapshot,
            trimResult = if (trimToBudget) {
                trimToSize(maxSizeKb, "put")
            } else {
                CacheTrimResult(
                    evictedCount = 0,
                    sizeKbAfter = currentSizeKb,
                    targetSizeKb = maxSizeKb,
                    remainingOverBudgetKb = (currentSizeKb - maxSizeKb).coerceAtLeast(0),
                    blockedByProtectedEntries = currentSizeKb > maxSizeKb,
                )
            },
        )
    }

    fun snapshot(): Map<TileKey, TileSnapshot> = entries.mapValues { it.value.snapshot }
    fun tierSnapshot(): Map<TileKey, TiledInkHistoryRenderer.HistoryPrefetchTier> = entries.mapValues { it.value.tier }

    fun promoteTier(key: TileKey, tier: TiledInkHistoryRenderer.HistoryPrefetchTier): Boolean {
        val entry = entries[key] ?: return false
        if (entry.tier.evictionRank >= tier.evictionRank) return false
        entries[key] = entry.copy(tier = tier)
        return true
    }

    /** Changes admission value without touching bitmap ownership or cache size. */
    fun demoteWhere(
        fromTier: TiledInkHistoryRenderer.HistoryPrefetchTier,
        toTier: TiledInkHistoryRenderer.HistoryPrefetchTier,
        keep: (TileKey, CacheEntry) -> Boolean,
    ): Int {
        require(fromTier != toTier) { "demoteWhere requires different tiers" }
        var demotedCount = 0
        for ((key, entry) in entries.toList()) {
            if (entry.tier != fromTier || keep(key, entry)) continue
            entries[key] = entry.copy(tier = toTier)
            demotedCount += 1
        }
        return demotedCount
    }

    fun promoteWhere(
        toTier: TiledInkHistoryRenderer.HistoryPrefetchTier,
        keep: (TileKey, CacheEntry) -> Boolean,
    ): Int {
        var promotedCount = 0
        for ((key, entry) in entries.toList()) {
            if (!keep(key, entry) || entry.tier.evictionRank >= toTier.evictionRank) continue
            entries[key] = entry.copy(tier = toTier)
            promotedCount += 1
        }
        return promotedCount
    }

    fun demoteStaleVisibleHigh(isCurrentVisible: (TileKey, CacheEntry) -> Boolean): Int {
        var demotedCount = 0
        for ((key, entry) in entries.toList()) {
            if (entry.tier != TiledInkHistoryRenderer.HistoryPrefetchTier.VisibleExact || isCurrentVisible(key, entry)) continue
            entries[key] = entry.copy(tier = TiledInkHistoryRenderer.HistoryPrefetchTier.CurrentPageHigh)
            demotedCount += 1
        }
        return demotedCount
    }

    fun evictAll(reason: String = "evictAll") {
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val (key, entry) = iterator.next()
            iterator.remove()
            currentSizeKb -= snapshotSizeKb(entry.snapshot)
            onEntryRemoved(true, reason, key, entry, null)
        }
        currentSizeKb = 0
    }

    fun trimToSize(targetSizeKb: Int, reason: String = "trimToSize"): CacheTrimResult {
        val safeTarget = targetSizeKb.coerceAtLeast(0)
        var evictedCount = 0
        while (currentSizeKb > safeTarget && entries.isNotEmpty()) {
            val victim = selectEvictionVictim() ?: break
            val entry = entries.remove(victim) ?: break
            currentSizeKb -= snapshotSizeKb(entry.snapshot)
            onEntryRemoved(true, reason, victim, entry, null)
            evictedCount += 1
        }
        val remainingOverBudgetKb = (currentSizeKb - safeTarget).coerceAtLeast(0)
        return CacheTrimResult(
            evictedCount = evictedCount,
            sizeKbAfter = currentSizeKb,
            targetSizeKb = safeTarget,
            remainingOverBudgetKb = remainingOverBudgetKb,
            blockedByProtectedEntries = remainingOverBudgetKb > 0 && selectEvictionVictim() == null,
        )
    }

    private fun selectEvictionVictim(): TileKey? =
        selectStaleEvictionVictim() ?: selectEvictionVictim(true) ?: selectEvictionVictim(false)

    private fun selectStaleEvictionVictim(): TileKey? {
        for ((key, entry) in entries) {
            if (!isProtected(key, entry) && isStale(key, entry)) return key
        }
        return null
    }

    private fun selectEvictionVictim(protectSamePageFallbackFloor: Boolean): TileKey? {
        var victimKey: TileKey? = null
        var victimTierRank = Int.MAX_VALUE
        val fallbackStats = if (protectSamePageFallbackFloor) samePageFallbackStats() else 0 to 0
        for ((key, entry) in entries) {
            if (isProtected(key, entry)) continue
            if (protectSamePageFallbackFloor && protectsSamePageFallbackFloor(entry, fallbackStats)) continue
            val rank = valueRank(entry.tier)
            if (rank < victimTierRank) {
                victimKey = key
                victimTierRank = rank
                if (rank == valueRank(TiledInkHistoryRenderer.HistoryPrefetchTier.FarLow)) break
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
