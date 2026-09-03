package com.lavacrafter.notes.ink

import android.graphics.Canvas
import android.graphics.Paint
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.documentBounds
import com.lavacrafter.notes.ink.image.ImageRasterBucket
import com.lavacrafter.notes.ink.image.ImageRasterBucketPolicy
import com.lavacrafter.notes.ink.image.ImageBitmapLease
import com.lavacrafter.notes.ink.image.ImageSourceKey
import kotlin.math.max
import kotlin.math.min

internal fun interface ImageBitmapProvider {
    fun acquireBestBitmap(sourceKey: ImageSourceKey, targetBucket: ImageRasterBucket): ImageBitmapLease?
}

internal data class ImageRenderObservation(
    val requiredMaxDimensionPx: Float,
    val targetMaxDimensionPx: Int,
    val presentedMaxDimensionPx: Int,
    val isFullSource: Boolean,
) {
    val effectiveDensity: Float
        get() = if (isFullSource) {
            1f
        } else {
            presentedMaxDimensionPx.toFloat() /
                min(requiredMaxDimensionPx, targetMaxDimensionPx.toFloat()).coerceAtLeast(1f)
        }
}

/** Draw-only image renderer. Its bitmap lookup is always an in-memory provider call. */
internal class ImageObjectRenderer(
    private val cacheBudgetBytes: Long,
    private val bitmapProvider: ImageBitmapProvider,
) {
    init {
        require(cacheBudgetBytes > 0L) { "Image cache budget must be positive" }
    }

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

    fun renderImage(
        canvas: Canvas,
        imageObject: ImageObjectData,
        noteId: Long,
        pageTopPx: Float,
        pageLeftPx: Float = 0f,
        scale: Float,
        collectObservation: Boolean = false,
    ): ImageRenderObservation? {
        val destination = imageObject.documentBounds(pageTopPx, pageLeftPx)
        if (destination.width() <= 0f || destination.height() <= 0f) {
            return null
        }
        val sourceKey = ImageSourceKey.of(noteId, imageObject.sourcePath)
        val targetBucket = ImageRasterBucketPolicy.bucketFor(
            documentWidth = imageObject.width,
            documentHeight = imageObject.height,
            stableRenderScale = scale,
            cacheBudgetBytes = cacheBudgetBytes,
        )
        val lease = bitmapProvider.acquireBestBitmap(sourceKey, targetBucket) ?: return null
        lease.use {
            val snapshot = it.snapshot
            val bitmap = snapshot.bitmap.takeUnless { candidate -> candidate.isRecycled } ?: return null
            val checkpoint = canvas.save()
            try {
                canvas.rotate(imageObject.rotationDegrees, destination.centerX(), destination.centerY())
                canvas.drawBitmap(bitmap, null, destination, bitmapPaint)
            } finally {
                canvas.restoreToCount(checkpoint)
            }
            return if (collectObservation) ImageRenderObservation(
                requiredMaxDimensionPx = max(
                    kotlin.math.abs(imageObject.width * scale),
                    kotlin.math.abs(imageObject.height * scale),
                ),
                targetMaxDimensionPx = targetBucket.maxDimensionPx,
                presentedMaxDimensionPx = max(bitmap.width, bitmap.height),
                isFullSource = snapshot.isFullSource,
            ) else null
        }
    }
}
