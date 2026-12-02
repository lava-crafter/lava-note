// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.lavacrafter.notes.data.NoteContentFileStore
import java.io.File
import kotlin.math.max

internal sealed interface ImageDecodeResult {
    data class Success(
        val bitmap: Bitmap,
        val sourceWidthPx: Int,
        val sourceHeightPx: Int,
        val isFullSource: Boolean,
    ) : ImageDecodeResult

    data object Failure : ImageDecodeResult
}

/** Testable, UI-independent sampled whole-image decode boundary. */
internal fun interface ImageBitmapDecoder {
    fun decode(request: ImageRasterRequest): ImageDecodeResult
}

internal class AndroidImageBitmapDecoder : ImageBitmapDecoder {
    override fun decode(request: ImageRasterRequest): ImageDecodeResult {
        val file = resolveImageFile(request.noteId, request.sourcePath, request.fileStore) ?: return ImageDecodeResult.Failure
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val sourceWidth = bounds.outWidth
            val sourceHeight = bounds.outHeight
            if (sourceWidth <= 0 || sourceHeight <= 0) return ImageDecodeResult.Failure

            var sampleSize = 1
            val sourceMax = max(sourceWidth, sourceHeight)
            while (sourceMax / (sampleSize * 2) >= request.key.bucket.maxDimensionPx) {
                sampleSize *= 2
            }
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = BitmapFactory.decodeFile(file.absolutePath, options) ?: return ImageDecodeResult.Failure
            ImageDecodeResult.Success(bitmap, sourceWidth, sourceHeight, isFullSource = sampleSize == 1)
        } catch (_: Exception) {
            ImageDecodeResult.Failure
        }
    }
}

internal fun resolveImageFile(
    noteId: Long,
    sourcePath: String,
    fileStore: NoteContentFileStore?,
): File? {
    val normalizedPath = sourcePath.removePrefix("./")
    if (fileStore != null) {
        val noteRelative = File(fileStore.noteDir(noteId), normalizedPath)
        if (noteRelative.exists()) return noteRelative

        val imageRelativePath = normalizedPath.removePrefix("images/")
        val imageAsset = File(fileStore.imageAssetsDir(noteId), imageRelativePath)
        if (imageAsset.exists()) return imageAsset
    }
    return if (normalizedPath.startsWith("/")) File(normalizedPath).takeIf { it.exists() } else null
}
