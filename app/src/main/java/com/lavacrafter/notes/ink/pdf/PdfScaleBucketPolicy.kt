// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

/** Fixed, bounded scale selection for canonical high-quality PDF tiles. */
internal object PdfScaleBucketPolicy {
    const val MAX_LINEAR_OVERSAMPLING: Float = 1.25f

    /**
     * Values are permille so their key identity is integer-only. Adjacent configured ratios do
     * not exceed [MAX_LINEAR_OVERSAMPLING], and Phase 3's 0.75x, 1.0x, and 6.75x anchors remain.
     */
    val DEFAULT_BUCKETS: List<PdfScaleBucketId> = listOf(
        PdfScaleBucketId(750),
        PdfScaleBucketId(900),
        PdfScaleBucketId(1_000),
        PdfScaleBucketId(1_250),
        PdfScaleBucketId(1_562),
        PdfScaleBucketId(1_952),
        PdfScaleBucketId(2_440),
        PdfScaleBucketId(3_050),
        PdfScaleBucketId(3_810),
        PdfScaleBucketId(4_760),
        PdfScaleBucketId(5_950),
        PdfScaleBucketId(6_750),
        PdfScaleBucketId(8_437),
        PdfScaleBucketId(10_000),
    )

    fun select(
        requiredPhysicalScale: Float,
        configuredBuckets: List<PdfScaleBucketId> = DEFAULT_BUCKETS,
    ): PdfScaleBucketId {
        require(requiredPhysicalScale.isFinite() && requiredPhysicalScale >= 0f) {
            "requiredPhysicalScale must be finite and non-negative"
        }
        validate(configuredBuckets)
        return configuredBuckets.firstOrNull { it.rasterScale >= requiredPhysicalScale }
            ?: configuredBuckets.last()
    }

    fun linearOversampling(
        selectedBucket: PdfScaleBucketId,
        requiredPhysicalScale: Float,
    ): Float {
        require(requiredPhysicalScale > 0f && requiredPhysicalScale.isFinite()) {
            "requiredPhysicalScale must be finite and positive"
        }
        return selectedBucket.rasterScale / requiredPhysicalScale
    }

    fun isWithinMaxLinearOversampling(
        selectedBucket: PdfScaleBucketId,
        requiredPhysicalScale: Float,
    ): Boolean = linearOversampling(selectedBucket, requiredPhysicalScale) <= MAX_LINEAR_OVERSAMPLING

    private fun validate(buckets: List<PdfScaleBucketId>) {
        require(buckets.isNotEmpty()) { "At least one configured bucket is required" }
        require(buckets.zipWithNext().all { (lower, upper) ->
            lower < upper && upper.rasterScale / lower.rasterScale <= MAX_LINEAR_OVERSAMPLING
        }) { "Buckets must be ascending and no more than $MAX_LINEAR_OVERSAMPLING apart" }
    }
}

/**
 * Holds the last settled PDF Tile bucket across pinch updates. The viewport's live transform
 * can change on every pinch event, but a new HIGH key space is created only after that gesture
 * settles. A pressure bucket remains an explicit temporary override.
 */
internal class PdfStableScaleBucket {
    private var stableBucket: PdfScaleBucketId? = null

    fun selectForScheduling(
        requiredPhysicalScale: Float,
        holdStableBucket: Boolean,
        pressureBucket: PdfScaleBucketId? = null,
    ): PdfScaleBucketId {
        pressureBucket?.let { return it }
        if (holdStableBucket) {
            return stableBucket ?: PdfScaleBucketPolicy.select(requiredPhysicalScale).also { stableBucket = it }
        }
        return PdfScaleBucketPolicy.select(requiredPhysicalScale).also { stableBucket = it }
    }

    /** Read-only draw-path lookup; it never changes the bucket identity. */
    fun currentForDrawing(
        requiredPhysicalScale: Float,
        pressureBucket: PdfScaleBucketId? = null,
    ): PdfScaleBucketId = pressureBucket ?: stableBucket ?: PdfScaleBucketPolicy.select(requiredPhysicalScale)

    fun reset() {
        stableBucket = null
    }
}
