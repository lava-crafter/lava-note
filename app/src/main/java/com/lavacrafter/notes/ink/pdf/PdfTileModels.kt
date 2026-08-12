package com.lavacrafter.notes.ink.pdf

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/** Stable identity for source-wide PDF render artifacts. */
@Serializable
internal data class PdfBaseKey(
    override val identity: PdfPageIdentity,
    override val sourceRevision: PdfSourceRevision,
) : PdfRasterKey {
    val pageIdentity: PdfPageIdentity get() = identity
}

/**
 * A discrete raster-scale identity. [scalePermille] deliberately avoids Float equality in keys.
 */
@JvmInline
@Serializable
internal value class PdfScaleBucketId(val scalePermille: Int) : Comparable<PdfScaleBucketId> {
    init {
        require(scalePermille > 0) { "scalePermille must be positive" }
    }

    val id: Int get() = scalePermille
    val value: Int get() = scalePermille
    val rasterScale: Float get() = scalePermille / PERMILLE.toFloat()
    val scale: Float get() = rasterScale
    val rasterScaleFloat: Float get() = rasterScale

    override fun compareTo(other: PdfScaleBucketId): Int = scalePermille.compareTo(other.scalePermille)

    companion object {
        const val PERMILLE: Int = 1_000

        fun fromRasterScale(rasterScale: Float): PdfScaleBucketId {
            require(rasterScale.isFinite() && rasterScale > 0f) { "rasterScale must be finite and positive" }
            val scaled = rasterScale.toDouble() * PERMILLE.toDouble()
            require(scaled.isFinite() && scaled <= Int.MAX_VALUE.toDouble()) {
                "rasterScale is too large to represent in permille: $rasterScale"
            }
            return PdfScaleBucketId(scaled.roundToInt())
        }

        fun fromScale(rasterScale: Float): PdfScaleBucketId = fromRasterScale(rasterScale)

        fun fromPermille(scalePermille: Int): PdfScaleBucketId = PdfScaleBucketId(scalePermille)
    }
}

/** Tile identity excludes viewport state, generation, and tile-edge configuration. */
@Serializable
internal data class PdfHighTileKey(
    override val identity: PdfPageIdentity,
    override val sourceRevision: PdfSourceRevision,
    val scaleBucketId: PdfScaleBucketId,
    val tileX: Int,
    val tileY: Int,
) : PdfRasterKey {
    val pageIdentity: PdfPageIdentity get() = identity
    val scaleBucket: PdfScaleBucketId get() = scaleBucketId
}

/** The complete key space used by the Simple Tile v2 raster queue. */
internal sealed interface PdfRasterKey {
    val identity: PdfPageIdentity
    val sourceRevision: PdfSourceRevision
}

internal enum class PdfTileGuardPolicy(val ringCount: Int) {
    NONE(0),
    ONE_RING(1),
    DIRECTIONAL_ONE_RING(1),
    ;

    companion object {
        fun fromRingCount(ringCount: Int): PdfTileGuardPolicy {
            require(ringCount in 0..1) { "Only one guard ring is supported" }
            return if (ringCount == 0) NONE else ONE_RING
        }
    }
}

internal typealias PdfGuardPolicy = PdfTileGuardPolicy

/** Page-local direction for the one-sided SMALL_MOVE guard ring. */
internal enum class PdfTileGuardDirection {
    NONE,
    TOP,
    BOTTOM,
}

internal data class PdfTilePlannerRequest(
    val pageRect: PdfPageTileRect,
    val visiblePageRect: PdfPageTileRect,
    val identity: PdfPageIdentity,
    val sourceRevision: PdfSourceRevision,
    val scaleBucketId: PdfScaleBucketId,
    val fixedTileEdgePx: Int = PdfTilePlanner.DEFAULT_HIGH_TILE_EDGE_PX,
    val guardPolicy: PdfTileGuardPolicy = PdfTileGuardPolicy.NONE,
    val guardDirection: PdfTileGuardDirection = PdfTileGuardDirection.NONE,
)

internal data class PdfTilePlannerResult(
    val visibleTileKeys: List<PdfHighTileKey>,
    val guardTileKeys: List<PdfHighTileKey>,
)

internal data class PdfTileGridSize(
    val columns: Int,
    val rows: Int,
    val pageWidthPx: Int,
    val pageHeightPx: Int,
)
