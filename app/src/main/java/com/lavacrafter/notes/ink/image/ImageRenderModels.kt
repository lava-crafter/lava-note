// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.image

import android.graphics.Bitmap
import com.lavacrafter.notes.data.NoteContentFileStore
import java.util.LinkedHashMap
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

internal data class ImageSourceKey(
    val noteId: Long,
    val normalizedSourcePath: String,
) {
    init {
        require(normalizedSourcePath == normalizedSourcePath.removePrefix("./")) {
            "Image source paths must be normalized"
        }
    }

    companion object {
        fun of(noteId: Long, sourcePath: String): ImageSourceKey =
            ImageSourceKey(noteId, sourcePath.removePrefix("./"))
    }
}

internal data class ImageRasterBucket(val maxDimensionPx: Int) {
    init {
        require(maxDimensionPx > 0) { "Raster bucket dimension must be positive" }
    }
}

/** Pure physical-pixel bucket policy shared by planning and cache lookup. */
internal object ImageRasterBucketPolicy {
    const val MIN_RASTER_DIMENSION_PX = 128
    const val MAX_RASTER_DIMENSION_PX = 4_096
    private const val BUCKET_MULTIPLIER = 1.25
    // BitmapFactory sampling is power-of-two; a decoded dimension can approach twice the bucket.
    private const val MAX_DECODE_BYTES_PER_BUCKET_PIXEL = 16L

    fun bucketFor(
        documentWidth: Float,
        documentHeight: Float,
        stableRenderScale: Float,
        cacheBudgetBytes: Long = Long.MAX_VALUE,
        maxRasterDimensionPx: Int = MAX_RASTER_DIMENSION_PX,
    ): ImageRasterBucket {
        val requiredMaxDimension = max(
            abs(documentWidth * stableRenderScale),
            abs(documentHeight * stableRenderScale),
        )
        return bucketForRequiredMaxDimension(
            requiredMaxDimension,
            cacheBudgetBytes,
            maxRasterDimensionPx,
        )
    }

    fun bucketForRequiredMaxDimension(
        requiredMaxDimensionPx: Float,
        cacheBudgetBytes: Long = Long.MAX_VALUE,
        maxRasterDimensionPx: Int = MAX_RASTER_DIMENSION_PX,
    ): ImageRasterBucket {
        require(cacheBudgetBytes > 0L) { "Image cache budget must be positive" }
        require(maxRasterDimensionPx > 0) { "Maximum raster dimension must be positive" }
        val budgetLimitedDimension = sqrt((cacheBudgetBytes / MAX_DECODE_BYTES_PER_BUCKET_PIXEL).toDouble())
            .toInt()
            .coerceAtLeast(1)
        val maximum = min(maxRasterDimensionPx, budgetLimitedDimension)
        var bucket = min(MIN_RASTER_DIMENSION_PX, maximum)
        val target = requiredMaxDimensionPx.takeIf { it.isFinite() }?.coerceAtLeast(1f) ?: 1f
        while (true) {
            val next = ceil(bucket * BUCKET_MULTIPLIER).toInt().coerceAtLeast(bucket + 1)
            if (target <= bucket || next > maximum) return ImageRasterBucket(bucket)
            bucket = next
        }
    }
}

internal data class ImageRasterKey(
    val sourceKey: ImageSourceKey,
    val bucket: ImageRasterBucket,
)

internal enum class ImageRasterPriority(val order: Int) {
    VISIBLE(0),
    NEARBY_PREFETCH(1),
}

/** A decode request remains independent of scene and viewport identity. */
internal data class ImageRasterRequest(
    val key: ImageRasterKey,
    val sourcePath: String,
    val noteId: Long,
    val fileStore: NoteContentFileStore?,
    val consumerImageIds: Set<String>,
    val priority: ImageRasterPriority,
) {
    init {
        require(noteId == key.sourceKey.noteId) { "Request note ID must match source key" }
        require(sourcePath.removePrefix("./") == key.sourceKey.normalizedSourcePath) {
            "Request path must match source key"
        }
    }

    val estimatedMaximumBytes: Long
        get() = key.bucket.maxDimensionPx.toLong() * key.bucket.maxDimensionPx * 16L
}

internal data class ImageDemand(
    val revision: Long,
    val requiredRequests: List<ImageRasterRequest> = emptyList(),
) {
    companion object {
        fun empty(revision: Long): ImageDemand = ImageDemand(revision)
    }
}

internal data class ImageBitmapSnapshot(
    val key: ImageRasterKey,
    val bitmap: Bitmap,
    val sourceWidthPx: Int,
    val sourceHeightPx: Int,
    val isFullSource: Boolean,
) {
    init {
        require(sourceWidthPx > 0 && sourceHeightPx > 0) { "Source dimensions must be positive" }
    }

    val allocationBytes: Long = bitmap.allocationByteCount.toLong().coerceAtLeast(bitmap.byteCount.toLong())
    val actualMaxDimensionPx: Int = max(bitmap.width, bitmap.height)
}

/** Pins a cache bitmap until the current Canvas draw has completed. */
internal class ImageBitmapLease private constructor(
    val snapshot: ImageBitmapSnapshot,
    private val release: () -> Unit,
) : Closeable {
    private val closed = AtomicBoolean(false)

    override fun close() {
        if (closed.compareAndSet(false, true)) release()
    }

    companion object {
        /** For short-lived callers that own the snapshot outside [ImageBitmapCache]. */
        fun unmanaged(snapshot: ImageBitmapSnapshot): ImageBitmapLease = ImageBitmapLease(snapshot) {}

        internal fun managed(snapshot: ImageBitmapSnapshot, release: () -> Unit): ImageBitmapLease =
            ImageBitmapLease(snapshot, release)
    }
}

/** Byte-accounted LRU cache with lease-aware recycling on eviction. */
internal class ImageBitmapCache(
    val budgetBytes: Long,
    private val onResidentEntryReleased: (ImageBitmapSnapshot) -> Unit = {},
) {
    init {
        require(budgetBytes > 0L) { "Image cache budget must be positive" }
    }

    private val lock = Any()
    private data class Entry(
        val snapshot: ImageBitmapSnapshot,
        var leaseCount: Int = 0,
        var resident: Boolean = true,
    )

    private val entries = LinkedHashMap<ImageRasterKey, Entry>(16, 0.75f, true)
    private var residentBytes = 0L
    private var hits = 0L
    private var misses = 0L

    fun acquireBest(sourceKey: ImageSourceKey, requiredBucket: ImageRasterBucket): ImageBitmapLease? = synchronized(lock) {
        val candidates = entries.values.filter {
            it.snapshot.key.sourceKey == sourceKey && !it.snapshot.bitmap.isRecycled
        }
        val adequate = candidates.filter {
            it.snapshot.isFullSource || it.snapshot.actualMaxDimensionPx >= requiredBucket.maxDimensionPx
        }.minByOrNull { it.snapshot.actualMaxDimensionPx }
        val selected = adequate ?: candidates.maxByOrNull { it.snapshot.actualMaxDimensionPx }
        if (selected == null) {
            misses += 1L
            return@synchronized null
        }
        hits += 1L
        entries[selected.snapshot.key]
        selected.leaseCount += 1
        ImageBitmapLease.managed(selected.snapshot) { release(selected) }
    }

    fun hasAdequateRaster(
        sourceKey: ImageSourceKey,
        requiredBucket: ImageRasterBucket,
        maximumReusableBytes: Long = Long.MAX_VALUE,
    ): Boolean = synchronized(lock) {
        val adequate = entries.values.firstOrNull { entry ->
            val snapshot = entry.snapshot
            snapshot.key.sourceKey == sourceKey &&
                !snapshot.bitmap.isRecycled &&
                snapshot.allocationBytes <= maximumReusableBytes &&
                (snapshot.isFullSource || snapshot.actualMaxDimensionPx >= requiredBucket.maxDimensionPx)
        }
        if (adequate == null) {
            misses += 1L
            false
        } else {
            hits += 1L
            entries[adequate.snapshot.key]
            true
        }
    }

    fun put(
        snapshot: ImageBitmapSnapshot,
        protectedSourceKeys: Set<ImageSourceKey> = emptySet(),
        maximumReusableBytes: Long = Long.MAX_VALUE,
    ): Boolean = synchronized(lock) {
        if (snapshot.bitmap.isRecycled || snapshot.allocationBytes > budgetBytes) {
            recycle(snapshot)
            return@synchronized false
        }
        val existing = entries.values.firstOrNull {
            val resident = it.snapshot
            resident.key.sourceKey == snapshot.key.sourceKey &&
                !resident.bitmap.isRecycled &&
                resident.allocationBytes <= maximumReusableBytes &&
                (resident.isFullSource || resident.actualMaxDimensionPx >= snapshot.actualMaxDimensionPx)
        }
        if (existing != null) {
            entries[existing.snapshot.key]
            if (existing.snapshot.bitmap !== snapshot.bitmap) recycle(snapshot)
            return@synchronized true
        }

        val replacing = entries[snapshot.key]
        var projected = residentBytes - (replacing?.snapshot?.allocationBytes ?: 0L) + snapshot.allocationBytes
        val requiredEvictionBytes = (projected - budgetBytes).coerceAtLeast(0L)
        val remainingBySource = entries.values.groupingBy { it.snapshot.key.sourceKey }.eachCount().toMutableMap()
        val evictionCandidates = entries.values.filter { entry ->
            if (entry === replacing) return@filter false
            val source = entry.snapshot.key.sourceKey
            val canEvict = source !in protectedSourceKeys || remainingBySource.getValue(source) > 1
            if (canEvict) remainingBySource[source] = remainingBySource.getValue(source) - 1
            canEvict
        }
        if (evictionCandidates.sumOf { it.snapshot.allocationBytes } < requiredEvictionBytes) {
            recycle(snapshot)
            return@synchronized false
        }
        val evictable = evictionCandidates.toMutableSet()
        while (projected > budgetBytes) {
            val victim = entries.entries.first { (_, entry) -> entry in evictable }
            entries.remove(victim.key)
            evictable.remove(victim.value)
            retire(victim.value)
            projected -= victim.value.snapshot.allocationBytes
        }
        entries.remove(snapshot.key)?.let { removed ->
            retire(removed)
        }
        entries[snapshot.key] = Entry(snapshot)
        residentBytes += snapshot.allocationBytes
        true
    }

    fun isResident(key: ImageRasterKey, bitmap: Bitmap): Boolean = synchronized(lock) {
        entries[key]?.takeIf { it.resident }?.snapshot?.bitmap === bitmap
    }

    fun evictKeys(keys: Set<ImageRasterKey>): Int = synchronized(lock) {
        val victims = keys.mapNotNull(entries::remove)
        victims.forEach(::retire)
        victims.size
    }

    fun evictSourcesExcept(keptSourceKeys: Set<ImageSourceKey>): Int = synchronized(lock) {
        val victims = entries.entries.filter { (key, _) -> key.sourceKey !in keptSourceKeys }
        victims.forEach { (key, entry) ->
            entries.remove(key)
            retire(entry)
        }
        victims.size
    }

    fun evictBitmaps(bitmaps: Collection<Bitmap>): Int = synchronized(lock) {
        val victims = entries.entries.filter { (_, entry) ->
            bitmaps.any { candidate -> candidate === entry.snapshot.bitmap }
        }
        victims.forEach { (key, entry) ->
            entries.remove(key)
            retire(entry)
        }
        victims.size
    }

    fun trimToBytes(
        targetBytes: Long,
        protectedSourceKeys: Set<ImageSourceKey> = emptySet(),
        evictProtectedWhenRequired: Boolean = true,
    ): Int = synchronized(lock) {
        var removed = 0
        val target = targetBytes.coerceAtLeast(0L)
        val remainingBySource = entries.values.groupingBy { it.snapshot.key.sourceKey }.eachCount().toMutableMap()
        while (residentBytes > target) {
            val victim = entries.entries.firstOrNull { (_, entry) ->
                val source = entry.snapshot.key.sourceKey
                source !in protectedSourceKeys || remainingBySource.getValue(source) > 1
            }
                ?: entries.entries.firstOrNull().takeIf { evictProtectedWhenRequired }
                ?: break
            entries.remove(victim.key)
            val source = victim.value.snapshot.key.sourceKey
            remainingBySource[source] = remainingBySource.getValue(source) - 1
            retire(victim.value)
            removed += 1
        }
        removed
    }

    fun clear() = synchronized(lock) {
        entries.values.forEach(::retire)
        entries.clear()
        residentBytes = 0L
    }

    fun entryCount(): Int = synchronized(lock) { entries.size }
    fun residentBytes(): Long = synchronized(lock) { residentBytes }
    fun hitCount(): Long = synchronized(lock) { hits }
    fun missCount(): Long = synchronized(lock) { misses }

    private fun release(entry: Entry) = synchronized(lock) {
        check(entry.leaseCount > 0) { "Image bitmap lease released too many times" }
        entry.leaseCount -= 1
        if (!entry.resident && entry.leaseCount == 0) recycleResident(entry.snapshot)
    }

    private fun retire(entry: Entry) {
        if (!entry.resident) return
        entry.resident = false
        residentBytes = (residentBytes - entry.snapshot.allocationBytes).coerceAtLeast(0L)
        if (entry.leaseCount == 0) recycleResident(entry.snapshot)
    }

    private fun recycleResident(snapshot: ImageBitmapSnapshot) {
        recycle(snapshot)
        onResidentEntryReleased(snapshot)
    }

    private fun recycle(snapshot: ImageBitmapSnapshot) {
        if (!snapshot.bitmap.isRecycled) snapshot.bitmap.recycle()
    }
}

internal data class ImageResourceReady(
    val sourceKey: ImageSourceKey,
    val consumerImageIds: Set<String>,
    val demandRevision: Long,
)

internal data class ImageCoordinatorSnapshot(
    val demandRevision: Long,
    val queuedCount: Int,
    val renderingKey: ImageRasterKey?,
    val cacheEntryCount: Int,
    val cacheBytes: Long,
    val cacheHits: Long,
    val cacheMisses: Long,
    val allocatorPlanGeneration: Long = 0L,
    val allocatorGrantedBytes: Long = 0L,
    val allocatorCapBytes: Long = 0L,
    val budgetBlockedVisibleCount: Int = 0,
)
