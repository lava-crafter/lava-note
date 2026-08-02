/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

package com.lavacrafter.notes.ink.pdf

import java.lang.Math.nextDown
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

/** One cached bitmap and its page-local region, computed once when the page index is captured. */
internal data class PdfCoverageCandidate(
    val snapshot: PdfBitmapSnapshot,
    val pageRegion: PdfPageTileRect,
)

/**
 * Small page-local spatial hash. Candidate indices preserve the priority order supplied at
 * construction, so queries do not need to sort cache keys or recalculate tile rectangles.
 */
internal class PdfCoverageSpatialIndex(
    private val candidates: List<PdfCoverageCandidate>,
) {
    private val cellSize: Float = chooseCellSize(candidates)
    private val indexData: Pair<Map<Long, IntArray>, IntArray> = buildIndex()
    private val candidateIndicesByCell: Map<Long, IntArray> = indexData.first
    private val globalCandidateIndices: IntArray = indexData.second

    val candidateCount: Int get() = candidates.size

    fun candidatesForRegion(
        targetRegion: PdfPageTileRect,
        minimumScaleBucket: Float = Float.NEGATIVE_INFINITY,
        eligibleKeys: Set<PdfBitmapCacheKey>? = null,
    ): List<PdfCoverageCandidate> {
        if (candidates.isEmpty() || targetRegion.width <= 0f || targetRegion.height <= 0f) {
            return emptyList()
        }
        val candidateIndices = HashSet<Int>()
        globalCandidateIndices.forEach(candidateIndices::add)
        val xRange = cellRange(targetRegion.left, targetRegion.right)
        val yRange = cellRange(targetRegion.top, targetRegion.bottom)
        for (cellY in yRange) {
            for (cellX in xRange) {
                candidateIndicesByCell[cellKey(cellX, cellY)]?.forEach(candidateIndices::add)
            }
        }
        if (candidateIndices.isEmpty()) return emptyList()
        return candidateIndices.asSequence()
            .sorted()
            .map(candidates::get)
            .filter { candidate ->
                val key = candidate.snapshot.cacheKey
                key.actualScaleBucket >= minimumScaleBucket &&
                    (eligibleKeys == null || key in eligibleKeys) &&
                    candidate.pageRegion.intersection(targetRegion) != null
            }
            .toList()
    }

    private fun buildIndex(): Pair<Map<Long, IntArray>, IntArray> {
        val buckets = HashMap<Long, MutableList<Int>>()
        val globalIndices = ArrayList<Int>()
        candidates.forEachIndexed { candidateIndex, candidate ->
            val xRange = cellRange(candidate.pageRegion.left, candidate.pageRegion.right)
            val yRange = cellRange(candidate.pageRegion.top, candidate.pageRegion.bottom)
            val coveredCellCount = xRange.count().toLong() * yRange.count().toLong()
            if (coveredCellCount > MAX_INDEXED_CELLS_PER_CANDIDATE) {
                globalIndices += candidateIndex
                return@forEachIndexed
            }
            for (cellY in yRange) {
                for (cellX in xRange) {
                    buckets.getOrPut(cellKey(cellX, cellY)) { ArrayList() } += candidateIndex
                }
            }
        }
        return buckets.mapValues { (_, indices) -> indices.toIntArray() } to globalIndices.toIntArray()
    }

    private fun cellRange(start: Float, end: Float): IntRange {
        if (!start.isFinite() || !end.isFinite() || end <= start) return IntRange.EMPTY
        val first = floor(start / cellSize).toInt()
        val inclusiveEnd = nextDown(end)
        val last = floor(inclusiveEnd / cellSize).toInt().coerceAtLeast(first)
        return first..last
    }

    private fun cellKey(x: Int, y: Int): Long {
        return (x.toLong() shl 32) xor (y.toLong() and 0xffffffffL)
    }

    companion object {
        private const val DEFAULT_CELL_SIZE_POINTS: Float = 128f
        private const val MIN_CELL_SIZE_POINTS: Float = 32f
        private const val MAX_CELL_SIZE_POINTS: Float = 256f
        private const val MAX_INDEXED_CELLS_PER_CANDIDATE: Long = 256L

        private fun chooseCellSize(candidates: List<PdfCoverageCandidate>): Float {
            val dimensions = candidates.mapNotNull { candidate ->
                min(candidate.pageRegion.width, candidate.pageRegion.height)
                    .takeIf { it.isFinite() && it > 0f }
            }.sorted()
            if (dimensions.isEmpty()) return DEFAULT_CELL_SIZE_POINTS
            return dimensions[dimensions.size / 2]
                .coerceIn(MIN_CELL_SIZE_POINTS, MAX_CELL_SIZE_POINTS)
        }
    }
}

/**
 * Resolves HIGH and NEAR_HIGH coverage without returning to the coordinator caches for every tile.
 * The index deliberately captures a stable cache view: snapshots admitted after construction are
 * presented by the next invalidate rather than changing composition midway through one draw pass.
 */
internal class PdfPageCoverageIndex private constructor(
    val identity: PdfPageIdentity,
    val sourceRevision: PdfSourceRevision,
    private val snapshotsByKey: Map<PdfBitmapCacheKey, PdfBitmapSnapshot>,
    private val highCandidates: PdfCoverageSpatialIndex,
    private val nearHighCandidates: PdfCoverageSpatialIndex,
) {
    val highCandidateCount: Int get() = highCandidates.candidateCount
    val nearHighCandidateCount: Int get() = nearHighCandidates.candidateCount
    val presentedCandidateCount: Int get() = nearHighCandidates.candidateCount
    val snapshotCount: Int get() = snapshotsByKey.size

    fun resolveHighQuality(request: PdfRenderRequest): PdfResolvedHighQualityCoverage {
        val normalizedRequest = request.normalizePdfViewportRequest()
        return resolveHighQuality(
            targetKey = normalizedRequest.cacheKey(),
            requiredScaleBucket = normalizedRequest.requiredScaleBucket,
        )
    }

    fun resolveHighQuality(
        targetKey: PdfBitmapCacheKey,
        requiredScaleBucket: Float = targetKey.actualScaleBucket,
    ): PdfResolvedHighQualityCoverage {
        val targetRegion = PdfPageTileCoverageResolver.rectFor(targetKey)
        if (targetKey.identity != identity || targetKey.sourceRevision != sourceRevision) {
            return uncovered(targetRegion)
        }
        // The exact-key hit is the common case while a visible HIGH grid is converging. Avoid a
        // spatial query and region subtraction when the captured cache already contains the exact
        // requested tile.
        snapshotsByKey[targetKey]
            ?.takeIf { targetKey.actualScaleBucket >= requiredScaleBucket }
            ?.let { snapshot ->
                return PdfResolvedHighQualityCoverage(
                    coveredRegions = listOf(PdfResolvedSnapshotCoverage(snapshot, targetRegion)),
                    uncoveredRegions = emptyList(),
                )
            }
        return resolve(
            targetRegion = targetRegion,
            candidates = highCandidates.candidatesForRegion(
                targetRegion = targetRegion,
                minimumScaleBucket = requiredScaleBucket,
            ),
        )
    }

    fun resolveNearHighQuality(request: PdfRenderRequest): PdfResolvedHighQualityCoverage {
        val normalizedRequest = request.normalizePdfViewportRequest()
        val targetKey = normalizedRequest.cacheKey()
        val targetRegion = PdfPageTileCoverageResolver.rectFor(targetKey)
        if (targetKey.identity != identity || targetKey.sourceRevision != sourceRevision) {
            return uncovered(targetRegion)
        }
        snapshotsByKey[targetKey]?.let { snapshot ->
            return PdfResolvedHighQualityCoverage(
                coveredRegions = listOf(PdfResolvedSnapshotCoverage(snapshot, targetRegion)),
                uncoveredRegions = emptyList(),
            )
        }
        return resolve(
            targetRegion = targetRegion,
            candidates = nearHighCandidates.candidatesForRegion(
                targetRegion = targetRegion,
                minimumScaleBucket = normalizedRequest.actualScaleBucket,
            ),
        )
    }

    /** Display-only HIGH composition at any captured scale. */
    fun resolveHighQualityFromKeys(
        targetRegion: PdfPageTileRect,
        keys: Collection<PdfBitmapCacheKey>,
    ): PdfResolvedHighQualityCoverage {
        if (keys.isEmpty()) return uncovered(targetRegion)
        return resolve(
            targetRegion = targetRegion,
            candidates = highCandidates.candidatesForRegion(
                targetRegion = targetRegion,
                eligibleKeys = keys.toHashSet(),
            ),
        )
    }

    /** Display-only HIGH/NEAR_HIGH composition. This must not satisfy final HIGH demand. */
    fun resolvePresentedQuality(
        targetRegion: PdfPageTileRect,
        keys: Collection<PdfBitmapCacheKey>,
    ): PdfResolvedHighQualityCoverage {
        if (keys.isEmpty()) return uncovered(targetRegion)
        return resolve(
            targetRegion = targetRegion,
            candidates = nearHighCandidates.candidatesForRegion(
                targetRegion = targetRegion,
                eligibleKeys = keys.toHashSet(),
            ),
        )
    }

    fun snapshotsForKeys(keys: Collection<PdfBitmapCacheKey>): List<PdfBitmapSnapshot> {
        return keys.mapNotNull(snapshotsByKey::get)
    }

    private fun resolve(
        targetRegion: PdfPageTileRect,
        candidates: List<PdfCoverageCandidate>,
    ): PdfResolvedHighQualityCoverage {
        val coverage = PdfPageTileCoverageResolver.resolveCandidates(
            targetRegion = targetRegion,
            candidates = candidates,
        )
        return PdfResolvedHighQualityCoverage(
            coveredRegions = coverage.coveredRegions.mapNotNull { region ->
                snapshotsByKey[region.cacheKey]?.let { snapshot ->
                    PdfResolvedSnapshotCoverage(snapshot, region.region)
                }
            },
            uncoveredRegions = coverage.uncoveredRegions,
        )
    }

    private fun uncovered(targetRegion: PdfPageTileRect): PdfResolvedHighQualityCoverage {
        return PdfResolvedHighQualityCoverage(
            coveredRegions = emptyList(),
            uncoveredRegions = listOf(targetRegion),
        )
    }

    companion object {
        fun create(
            identity: PdfPageIdentity,
            sourceRevision: PdfSourceRevision,
            highSnapshots: Collection<PdfBitmapSnapshot>,
            nearHighSnapshots: Collection<PdfBitmapSnapshot>,
            targetRegion: PdfPageTileRect? = null,
        ): PdfPageCoverageIndex {
            val validHighSnapshots = highSnapshots
                .filterValid(identity, sourceRevision, PdfRenderQuality.HIGH)
                .filterForRegion(targetRegion)
            val validNearHighSnapshots = nearHighSnapshots
                .filterValid(identity, sourceRevision, PdfRenderQuality.NEAR_HIGH)
                .filterForRegion(targetRegion)
            val snapshotsByKey = LinkedHashMap<PdfBitmapCacheKey, PdfBitmapSnapshot>(
                validHighSnapshots.size + validNearHighSnapshots.size,
            )
            validHighSnapshots.forEach { snapshotsByKey[it.cacheKey] = it }
            validNearHighSnapshots.forEach { snapshotsByKey[it.cacheKey] = it }

            val candidates = snapshotsByKey.values.map { snapshot ->
                PdfCoverageCandidate(
                    snapshot = snapshot,
                    pageRegion = PdfPageTileCoverageResolver.rectFor(snapshot.cacheKey),
                )
            }
            val highCandidates = candidates
                .filter { it.snapshot.cacheKey.quality == PdfRenderQuality.HIGH }
                .sortedWith(highCandidateComparator)
            val nearHighCandidates = candidates
                .filter { it.snapshot.cacheKey.quality.usesHighQualityRaster }
                .sortedWith(presentedCandidateComparator)

            return PdfPageCoverageIndex(
                identity = identity,
                sourceRevision = sourceRevision,
                snapshotsByKey = snapshotsByKey.toMap(),
                highCandidates = PdfCoverageSpatialIndex(highCandidates),
                nearHighCandidates = PdfCoverageSpatialIndex(nearHighCandidates),
            )
        }

        private val highCandidateComparator =
            compareByDescending<PdfCoverageCandidate> { it.snapshot.cacheKey.actualScaleBucket }
                .thenBy { it.snapshot.cacheKey.offsetY }
                .thenBy { it.snapshot.cacheKey.offsetX }
                .thenBy { it.snapshot.cacheKey.widthPx }
                .thenBy { it.snapshot.cacheKey.heightPx }

        private val presentedCandidateComparator =
            compareByDescending<PdfCoverageCandidate> { it.snapshot.cacheKey.quality.rank }
                .thenByDescending { it.snapshot.cacheKey.actualScaleBucket }
                .thenBy { it.snapshot.cacheKey.offsetY }
                .thenBy { it.snapshot.cacheKey.offsetX }
                .thenBy { it.snapshot.cacheKey.widthPx }
                .thenBy { it.snapshot.cacheKey.heightPx }

        private fun Collection<PdfBitmapSnapshot>.filterValid(
            identity: PdfPageIdentity,
            sourceRevision: PdfSourceRevision,
            quality: PdfRenderQuality,
        ): List<PdfBitmapSnapshot> {
            return filter { snapshot ->
                val key = snapshot.cacheKey
                !snapshot.bitmap.isRecycled &&
                    key.identity == identity &&
                    key.sourceRevision == sourceRevision &&
                    key.quality == quality &&
                    !key.isWholePage
            }
        }

        private fun Collection<PdfBitmapSnapshot>.filterForRegion(
            targetRegion: PdfPageTileRect?,
        ): List<PdfBitmapSnapshot> = if (targetRegion == null) {
            toList()
        } else {
            filter { snapshot ->
                PdfPageTileCoverageResolver.rectFor(snapshot.cacheKey).intersection(targetRegion) != null
            }
        }
    }
}

/** Shared normalization used by coordinator lookups and immutable page coverage snapshots. */
internal fun PdfRenderRequest.normalizePdfViewportRequest(): PdfRenderRequest {
    val maxDimension = PdfRenderScalePolicy.MAX_RENDER_DIMENSION
    if (widthPx <= maxDimension && heightPx <= maxDimension) return this
    val ratio = min(
        maxDimension.toFloat() / widthPx.coerceAtLeast(1),
        maxDimension.toFloat() / heightPx.coerceAtLeast(1),
    )
    return if (isWholePage) {
        copy(
            widthPx = (widthPx * ratio).roundToInt().coerceIn(1, maxDimension),
            heightPx = (heightPx * ratio).roundToInt().coerceIn(1, maxDimension),
            scaleBucket = scaleBucket * ratio,
        )
    } else {
        copy(
            widthPx = (widthPx * ratio).roundToInt().coerceIn(1, maxDimension),
            heightPx = (heightPx * ratio).roundToInt().coerceIn(1, maxDimension),
            scaleBucket = scaleBucket * ratio,
            offsetX = offsetX * ratio,
            offsetY = offsetY * ratio,
        )
    }
}
