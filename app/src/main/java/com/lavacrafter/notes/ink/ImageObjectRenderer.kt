package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.documentBounds
import com.lavacrafter.notes.ink.image.ImageRasterBucket
import com.lavacrafter.notes.ink.image.ImageRasterBucketPolicy
import com.lavacrafter.notes.ink.image.ImageSourceKey

internal fun interface ImageBitmapProvider {
    fun bestBitmap(sourceKey: ImageSourceKey, targetBucket: ImageRasterBucket): Bitmap?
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
    ) {
        val destination = imageObject.documentBounds(pageTopPx, pageLeftPx)
        if (destination.width() <= 0f || destination.height() <= 0f) {
            return
        }
        val sourceKey = ImageSourceKey.of(noteId, imageObject.sourcePath)
        val targetBucket = ImageRasterBucketPolicy.bucketFor(
            documentWidth = imageObject.width,
            documentHeight = imageObject.height,
            stableRenderScale = scale,
            cacheBudgetBytes = cacheBudgetBytes,
        )
        val bitmap = bitmapProvider.bestBitmap(sourceKey, targetBucket)
            ?.takeUnless(Bitmap::isRecycled)
            ?: return
        val checkpoint = canvas.save()
        canvas.rotate(imageObject.rotationDegrees, destination.centerX(), destination.centerY())
        canvas.drawBitmap(bitmap, null, destination, bitmapPaint)
        canvas.restoreToCount(checkpoint)
    }
}
