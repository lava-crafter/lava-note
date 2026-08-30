package com.lavacrafter.notes.ink.image

import android.graphics.Bitmap
import com.lavacrafter.notes.data.NoteContentFileStore
import java.util.LinkedHashMap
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

/** Byte-accounted LRU cache. Eviction only drops the cache reference; it never recycles a bitmap. */
internal class ImageBitmapCache(val budgetBytes: Long) {
    init {
        require(budgetBytes > 0L) { "Image cache budget must be positive" }
    }

    private val lock = Any()
    private val entries = LinkedHashMap<ImageRasterKey, ImageBitmapSnapshot>(16, 0.75f, true)
    private var residentBytes = 0L
    private var hits = 0L
    private var misses = 0L

    fun bestFor(sourceKey: ImageSourceKey, requiredBucket: ImageRasterBucket): ImageBitmapSnapshot? = synchronized(lock) {
        val candidates = entries.values.filter { it.key.sourceKey == sourceKey && !it.bitmap.isRecycled }
        val adequate = candidates.filter { it.isFullSource || it.actualMaxDimensionPx >= requiredBucket.maxDimensionPx }
            .minByOrNull { it.actualMaxDimensionPx }
        val selected = adequate ?: candidates.maxByOrNull { it.actualMaxDimensionPx }
        if (selected == null) {
            misses += 1L
            return@synchronized null
        }
        hits += 1L
        // Access through the map updates access order for the selected LRU entry.
        entries[selected.key]
    }

    fun hasAdequateRaster(sourceKey: ImageSourceKey, requiredBucket: ImageRasterBucket): Boolean = synchronized(lock) {
        val adequate = entries.values.firstOrNull {
            it.key.sourceKey == sourceKey &&
                !it.bitmap.isRecycled &&
                (it.isFullSource || it.actualMaxDimensionPx >= requiredBucket.maxDimensionPx)
        }
        if (adequate == null) {
            misses += 1L
            false
        } else {
            hits += 1L
            entries[adequate.key]
            true
        }
    }

    fun put(snapshot: ImageBitmapSnapshot): Boolean = synchronized(lock) {
        if (snapshot.bitmap.isRecycled || snapshot.allocationBytes > budgetBytes) return@synchronized false
        val existing = entries.values.firstOrNull {
            it.key.sourceKey == snapshot.key.sourceKey &&
                (it.isFullSource || it.actualMaxDimensionPx >= snapshot.actualMaxDimensionPx)
        }
        if (existing != null) return@synchronized true

        val replacing = entries[snapshot.key]
        var projected = residentBytes - (replacing?.allocationBytes ?: 0L) + snapshot.allocationBytes
        while (projected > budgetBytes) {
            val victim = entries.entries.firstOrNull { it.key != snapshot.key } ?: return@synchronized false
            entries.remove(victim.key)
            residentBytes = (residentBytes - victim.value.allocationBytes).coerceAtLeast(0L)
            projected -= victim.value.allocationBytes
        }
        entries.remove(snapshot.key)?.let { removed ->
            residentBytes = (residentBytes - removed.allocationBytes).coerceAtLeast(0L)
        }
        entries[snapshot.key] = snapshot
        residentBytes += snapshot.allocationBytes
        true
    }

    fun trimToBytes(targetBytes: Long): Int = synchronized(lock) {
        var removed = 0
        while (residentBytes > targetBytes.coerceAtLeast(0L)) {
            val victim = entries.entries.firstOrNull() ?: break
            entries.remove(victim.key)
            residentBytes = (residentBytes - victim.value.allocationBytes).coerceAtLeast(0L)
            removed += 1
        }
        removed
    }

    fun clear() = synchronized(lock) {
        entries.clear()
        residentBytes = 0L
    }

    fun entryCount(): Int = synchronized(lock) { entries.size }
    fun residentBytes(): Long = synchronized(lock) { residentBytes }
    fun hitCount(): Long = synchronized(lock) { hits }
    fun missCount(): Long = synchronized(lock) { misses }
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
)
