// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import android.graphics.Canvas
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.ink.image.AndroidImageBitmapDecoder
import com.lavacrafter.notes.ink.image.ImageBitmapDecoder
import com.lavacrafter.notes.ink.image.ImageDecodeResult
import com.lavacrafter.notes.ink.image.ImageBitmapLease
import com.lavacrafter.notes.ink.image.ImageRasterBucketPolicy
import com.lavacrafter.notes.ink.image.ImageRasterKey
import com.lavacrafter.notes.ink.image.ImageRasterPriority
import com.lavacrafter.notes.ink.image.ImageRasterRequest
import com.lavacrafter.notes.ink.image.ImageSourceKey

/**
 * Blocking adapter for offscreen export and thumbnail jobs. Interactive canvas drawing must use
 * [ImageObjectRenderer] with the image render coordinator's resident cache instead.
 */
internal class FileImageObjectRenderer(
    private val decoder: ImageBitmapDecoder = AndroidImageBitmapDecoder(),
) {

    fun renderImage(
        canvas: Canvas,
        imageObject: ImageObjectData,
        noteId: Long,
        fileStore: NoteContentFileStore?,
        pageTopPx: Float,
        pageLeftPx: Float = 0f,
        scale: Float,
    ) {
        val sourceKey = ImageSourceKey.of(noteId, imageObject.sourcePath)
        val bucket = ImageRasterBucketPolicy.bucketFor(
            documentWidth = imageObject.fullSourceWidth,
            documentHeight = imageObject.fullSourceHeight,
            stableRenderScale = scale,
        )
        val request = ImageRasterRequest(
            key = ImageRasterKey(sourceKey, bucket),
            sourcePath = imageObject.sourcePath,
            noteId = noteId,
            fileStore = fileStore,
            consumerImageIds = setOf(imageObject.id.toString()),
            priority = ImageRasterPriority.VISIBLE,
        )
        val result = decoder.decode(request) as? ImageDecodeResult.Success ?: return
        try {
            val snapshot = com.lavacrafter.notes.ink.image.ImageBitmapSnapshot(
                key = request.key,
                bitmap = result.bitmap,
                sourceWidthPx = result.sourceWidthPx,
                sourceHeightPx = result.sourceHeightPx,
                isFullSource = result.isFullSource,
            )
            ImageObjectRenderer(Long.MAX_VALUE) { _, _ -> ImageBitmapLease.unmanaged(snapshot) }.renderImage(
                canvas = canvas,
                imageObject = imageObject,
                noteId = noteId,
                pageTopPx = pageTopPx,
                pageLeftPx = pageLeftPx,
                scale = scale,
            )
        } finally {
            if (!result.bitmap.isRecycled) result.bitmap.recycle()
        }
    }
}
