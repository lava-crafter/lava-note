package com.lavacrafter.notes.ink.pdf

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

@JvmInline
@Serializable
internal value class PdfScaleBucketId(val scalePermille: Int) : Comparable<PdfScaleBucketId> {
    init {
        require(scalePermille > 0) { "scalePermille must be positive" }
    }

    val rasterScale: Float get() = scalePermille / 1_000f

    override fun compareTo(other: PdfScaleBucketId): Int = scalePermille.compareTo(other.scalePermille)

    companion object {
        fun fromRasterScale(rasterScale: Float): PdfScaleBucketId {
            require(rasterScale.isFinite() && rasterScale > 0f) { "rasterScale must be finite and positive" }
            return PdfScaleBucketId((rasterScale * 1_000f).roundToInt())
        }
    }
}

internal sealed interface PdfRasterKey {
    val identity: PdfPageIdentity
    val sourceRevision: PdfSourceRevision
}

@Serializable
internal data class PdfBaseKey(
    override val identity: PdfPageIdentity,
    override val sourceRevision: PdfSourceRevision,
) : PdfRasterKey

@Serializable
internal data class PdfHighTileKey(
    override val identity: PdfPageIdentity,
    override val sourceRevision: PdfSourceRevision,
    val scaleBucketId: PdfScaleBucketId,
    val tileX: Int,
    val tileY: Int,
    val fixedTileEdgePx: Int = PdfTilePlanner.DEFAULT_HIGH_TILE_EDGE_PX,
) : PdfRasterKey
{
    init {
        require(fixedTileEdgePx > 0) { "fixedTileEdgePx must be positive" }
    }

    val scaleBucket: PdfScaleBucketId get() = scaleBucketId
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
