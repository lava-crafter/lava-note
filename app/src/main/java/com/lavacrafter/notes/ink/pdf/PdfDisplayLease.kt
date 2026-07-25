package com.lavacrafter.notes.ink.pdf

internal enum class PdfDisplayDowngradeReason {
    HighQualityResourceEvicted,
    SourceChanged,
    ViewportDisjoint,
    BitmapInvalid,
    DecodeFailed,
}

internal data class PdfDisplayLeaseKey(
    val viewportId: Long,
    val identity: PdfPageIdentity,
)

internal data class PdfDisplayLease(
    val key: PdfDisplayLeaseKey,
    val quality: PdfRenderQuality,
    val scaleBucket: Float,
    val sceneGeneration: Long,
    val sourceRevision: PdfSourceRevision,
    val coverageRegion: PdfPageTileRect,
    val bitmapKeys: Set<PdfBitmapCacheKey>,
    val isComplete: Boolean,
    val downgradeReason: PdfDisplayDowngradeReason? = null,
)

internal data class PdfDisplayLeaseCandidate(
    val key: PdfDisplayLeaseKey,
    val quality: PdfRenderQuality,
    val scaleBucket: Float,
    val sceneGeneration: Long,
    val sourceRevision: PdfSourceRevision,
    val coverageRegion: PdfPageTileRect,
    val bitmapKeys: Set<PdfBitmapCacheKey>,
    val isComplete: Boolean,
    val retainedBitmapKeysAvailable: Boolean,
    val bitmapValid: Boolean = true,
    val decodeFailed: Boolean = false,
)

internal data class PdfDisplayLeaseResolution(
    val lease: PdfDisplayLease,
    val retainedPreviousHighQuality: Boolean,
)

/** Viewport-local monotonic display-quality policy. Bitmap storage remains coordinator-owned. */
internal class PdfDisplayLeaseManager {
    private val leases = LinkedHashMap<PdfDisplayLeaseKey, PdfDisplayLease>()

    fun resolve(candidate: PdfDisplayLeaseCandidate): PdfDisplayLeaseResolution {
        val previous = leases[candidate.key]
        if (previous != null && candidate.sceneGeneration < previous.sceneGeneration) {
            return PdfDisplayLeaseResolution(previous, retainedPreviousHighQuality = true)
        }
        if (
            previous == null ||
            candidate.quality.rank > previous.quality.rank ||
            (candidate.quality == previous.quality && (candidate.isComplete || !previous.isComplete))
        ) {
            return publish(candidate, downgradeReason = null)
        }

        val downgradeReason = when {
            candidate.sourceRevision != previous.sourceRevision -> PdfDisplayDowngradeReason.SourceChanged
            candidate.coverageRegion.intersection(previous.coverageRegion) == null -> PdfDisplayDowngradeReason.ViewportDisjoint
            !candidate.bitmapValid -> PdfDisplayDowngradeReason.BitmapInvalid
            candidate.decodeFailed -> PdfDisplayDowngradeReason.DecodeFailed
            !candidate.retainedBitmapKeysAvailable -> PdfDisplayDowngradeReason.HighQualityResourceEvicted
            else -> null
        }
        if (downgradeReason == null) {
            return PdfDisplayLeaseResolution(previous, retainedPreviousHighQuality = true)
        }
        return publish(candidate, downgradeReason)
    }

    fun current(key: PdfDisplayLeaseKey): PdfDisplayLease? = leases[key]

    fun clear() {
        leases.clear()
    }

    private fun publish(
        candidate: PdfDisplayLeaseCandidate,
        downgradeReason: PdfDisplayDowngradeReason?,
    ): PdfDisplayLeaseResolution {
        val lease = PdfDisplayLease(
            key = candidate.key,
            quality = candidate.quality,
            scaleBucket = candidate.scaleBucket,
            sceneGeneration = candidate.sceneGeneration,
            sourceRevision = candidate.sourceRevision,
            coverageRegion = candidate.coverageRegion,
            bitmapKeys = candidate.bitmapKeys,
            isComplete = candidate.isComplete,
            downgradeReason = downgradeReason,
        )
        leases[candidate.key] = lease
        return PdfDisplayLeaseResolution(lease, retainedPreviousHighQuality = false)
    }

    private val PdfRenderQuality.rank: Int
        get() = when (this) {
            PdfRenderQuality.LOW -> 0
            PdfRenderQuality.MEDIUM -> 1
            PdfRenderQuality.NEAR_HIGH -> 2
            PdfRenderQuality.HIGH -> 3
        }
}

/**
 * Keeps the fallback actually painted by each visible viewport out of ordinary LRU
 * eviction. This is deliberately separate from [PdfDisplayLease]: a complete HIGH
 * lease must not discard the lower-quality safety net until the viewport moves or
 * a memory-critical path explicitly needs to reclaim it.
 */
internal class PdfVisibleFallbackLeaseRegistry {
    private data class Entry(
        val generation: Long,
        val lastSeenGenerationByKey: Map<PdfBitmapCacheKey, Long>,
    )

    private val entries = LinkedHashMap<Long, Entry>()

    fun handoff(viewportId: Long, generation: Long) {
        val previous = entries[viewportId]
        if (previous == null || previous.generation != generation) {
            entries[viewportId] = Entry(
                generation = generation,
                // Keep the preceding viewport generation until its replacement has
                // been drawn. The current page reaffirms its fallback every frame.
                lastSeenGenerationByKey = previous
                    ?.lastSeenGenerationByKey
                    ?.filterValues { it >= generation - 1L }
                    .orEmpty(),
            )
        }
    }

    fun protect(viewportId: Long, generation: Long, key: PdfBitmapCacheKey) {
        val previous = entries[viewportId]
        val existing = if (previous?.generation == generation) {
            previous.lastSeenGenerationByKey.filterValues { it >= generation - 1L }
        } else {
            emptyMap()
        }
        entries[viewportId] = Entry(generation, existing + (key to generation))
    }

    fun contains(key: PdfBitmapCacheKey): Boolean = entries.values.any { entry ->
        (entry.lastSeenGenerationByKey[key] ?: Long.MIN_VALUE) >= entry.generation - 1L
    }

    fun clear(viewportId: Long) {
        entries.remove(viewportId)
    }

    fun clearNote(noteId: Long) {
        entries.entries.removeIf { (_, entry) ->
            entry.lastSeenGenerationByKey.keys.any { it.identity.noteId == noteId }
        }
    }

    fun clear() {
        entries.clear()
    }
}
