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
