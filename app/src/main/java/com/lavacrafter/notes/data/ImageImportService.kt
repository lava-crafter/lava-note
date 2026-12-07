// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.annotation.VisibleForTesting
import java.io.Closeable
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** An image asset written outside the note lock, waiting for [ImageImportService.commitLocked]. */
internal class StagedImage(
    val noteId: Long,
    val asset: StagedAsset,
    val extension: String,
    val intrinsicWidth: Int,
    val intrinsicHeight: Int,
) : Closeable by asset

/**
 * Imports immutable image assets and creates branch-local image placements, in two steps:
 * [stage] copies or encodes the source without the note lock; [commitLocked]
 * publishes the asset and writes the placement while the caller holds the lock.
 */
internal class ImageImportService(
    context: Context,
    private val fileStore: NoteContentFileStore,
    private val sharedContentStore: SharedNoteContentStore,
    private val branchStore: NoteBranchStore,
    private val imageBranchStore: ImageBranchStore,
    private val branchPageContentStore: BranchPageContentStore,
    /** (noteId, floor): one new image ID, see [PageMetadataStore.allocateImageObjectIds]. */
    private val allocateImageObjectId: (Long, Long) -> Long,
    private val quarantine: NoteQuarantine = NoteQuarantine(fileStore),
) {
    private val applicationContext = context.applicationContext

    /**
     * Writes the asset for [sourceUri] to a staging file of [noteId]'s `images/`: a copy of the
     * source, or for [ImageImportAssetPolicy.CLIPBOARD_LOSSLESS_WEBP] a lossless WebP encoding of it.
     * Null when the source is unsupported, unreadable or not decodable; the staging file is then
     * gone. Cancellation propagates. Must not be called with the note lock held.
     */
    suspend fun stage(noteId: Long, sourceUri: Uri, assetPolicy: ImageImportAssetPolicy): StagedImage? {
        val sourceExtension = sharedContentStore.resolveSupportedImageExtension(sourceUri)
        if (assetPolicy == ImageImportAssetPolicy.PRESERVE_SOURCE && sourceExtension == null) {
            Log.w(TAG, "unsupported source uri=$sourceUri type=${applicationContext.contentResolver.getType(sourceUri)}")
            return null
        }
        val extension = if (assetPolicy == ImageImportAssetPolicy.CLIPBOARD_LOSSLESS_WEBP) "webp" else requireNotNull(sourceExtension)
        val imageAssetsDir = fileStore.ensureImageAssetsDir(noteId)
        val asset = when (assetPolicy) {
            ImageImportAssetPolicy.PRESERVE_SOURCE -> stageCopy(applicationContext, sourceUri, imageAssetsDir, TAG)
            ImageImportAssetPolicy.CLIPBOARD_LOSSLESS_WEBP -> stageLosslessWebp(sourceUri, imageAssetsDir, noteId)
        } ?: return null
        try {
            val dimensions = sharedContentStore.readBitmapDimensions(asset.file)
            if (dimensions == null) {
                Log.w(TAG, "unable to decode bounds noteId=$noteId uri=$sourceUri")
                asset.close()
                return null
            }
            return StagedImage(noteId, asset, extension, dimensions.first, dimensions.second)
        } catch (failure: Throwable) {
            asset.close()
            throw failure
        }
    }

    /**
     * Publishes [staged] as `images/<sha256>.<extension>`, or reuses that file when the note already
     * has it, and adds its placement to [branchId]. The caller holds the note lock and
     * has ensured the branch registry. Nothing here suspends: the caller runs it after writing the
     * pending-sync marker, and a cancellation in between would leave that marker set. Null, with
     * the asset discarded by the caller's [StagedImage.close], when the target page is gone:
     * [pageId] when given, else [pageIndex].
     */
    fun commitLocked(
        staged: StagedImage,
        branchId: String,
        pageIndex: Int,
        pageWidthPx: Float,
        pageHeightPx: Float,
        pageId: Long?,
        centerXOnPage: Float? = null,
        centerYOnPage: Float? = null,
        placement: ImageObjectData? = null,
    ): ImageImportResult? {
        val noteId = staged.noteId
        val pages = branchPageContentStore.loadPageContents(noteId, branchId)
        val page = if (pageId != null) pages.firstOrNull { it.pageId == pageId } else pages.getOrNull(pageIndex)
        if (page == null) {
            Log.w(TAG, "target page gone noteId=$noteId branchId=$branchId pageId=$pageId pageIndex=$pageIndex")
            return null
        }
        val existingObjects = imageBranchStore.readImageObjects(noteId, branchId)
        val nextId = allocateImageObjectId(noteId, (existingObjects.maxOfOrNull { it.id } ?: 0L) + 1L)
        val imageAssetsDir = fileStore.ensureImageAssetsDir(noteId)
        val targetFileName = staged.asset.assetName(staged.extension)
        val target = File(imageAssetsDir, targetFileName)
        val targetSize = sharedContentStore.fitImageSize(
            intrinsicWidth = staged.intrinsicWidth,
            intrinsicHeight = staged.intrinsicHeight,
            pageWidthPx = pageWidthPx,
            pageHeightPx = pageHeightPx,
        )
        val imageObject = ImageObjectData(
            id = nextId,
            pageIndex = page.pageIndex,
            pageId = page.pageId,
            sourcePath = "images/$targetFileName",
            xOnPage = ((pageWidthPx - targetSize.first) * 0.5f).coerceAtLeast(0f),
            yOnPage = ((pageHeightPx - targetSize.second) * 0.5f).coerceAtLeast(0f),
            width = targetSize.first,
            height = targetSize.second,
            intrinsicWidth = staged.intrinsicWidth,
            intrinsicHeight = staged.intrinsicHeight,
        ).let { imported ->
            if (placement == null) imported else imported.copy(
                width = placement.width,
                height = placement.height,
                rotationDegrees = placement.rotationDegrees,
                crop = placement.crop,
            )
        }
        val centeredImageObject = imageObject.copy(
            xOnPage = ((centerXOnPage ?: pageWidthPx * 0.5f) - imageObject.width * 0.5f)
                .coerceIn(0f, (pageWidthPx - imageObject.width).coerceAtLeast(0f)),
            yOnPage = ((centerYOnPage ?: pageHeightPx * 0.5f) - imageObject.height * 0.5f)
                .coerceIn(0f, (pageHeightPx - imageObject.height).coerceAtLeast(0f)),
        )
        try {
            // Inside the try: publish can fail after its rename (the directory fsync), and the
            // file it created is then the one to delete; StagedImage.close only deletes the staging file.
            staged.asset.publish(target) { quarantine.keepReplacedAsset(noteId, it) }
            imageBranchStore.writeImageObjects(
                noteId,
                branchId,
                (existingObjects + centeredImageObject).normalizedImageObjects(),
            )
        } catch (error: Throwable) {
            // A file that was there before stays: other placements use it.
            staged.asset.created?.let { created ->
                // The snapshot write can fail after its own rename; only then is the asset referenced.
                val referenced = runCatching {
                    imageBranchStore.readImageObjectsForAssetScan(noteId, branchId).orEmpty().any { it.sourcePath == centeredImageObject.sourcePath }
                }.getOrDefault(true)
                if (!referenced) created.delete()
            }
            throw error
        }
        Log.d(
            TAG,
            "success noteId=$noteId branchId=$branchId path=${centeredImageObject.sourcePath} page=${centeredImageObject.pageIndex} size=${centeredImageObject.width}x${centeredImageObject.height}",
        )
        return ImageImportResult(imageObject = centeredImageObject, sourcePath = centeredImageObject.sourcePath)
    }

    /**
     * [stage] and [commitLocked] in one go, without the note lock, the deleted-note check or the
     * page-store mirror. Tests only; production imports go through [NoteContentRepository.importImage].
     */
    @VisibleForTesting
    suspend fun import(
        noteId: Long,
        branchId: String,
        sourceUri: Uri,
        pageIndex: Int,
        pageWidthPx: Float,
        pageHeightPx: Float,
        pageId: Long?,
        centerXOnPage: Float? = null,
        centerYOnPage: Float? = null,
        assetPolicy: ImageImportAssetPolicy = ImageImportAssetPolicy.PRESERVE_SOURCE,
        placement: ImageObjectData? = null,
    ): ImageImportResult? {
        if (!isValidPageSize(pageWidthPx, pageHeightPx)) return null
        return stage(noteId, sourceUri, assetPolicy)?.use { staged ->
            branchStore.ensureBranches(noteId)
            commitLocked(staged, branchId, pageIndex, pageWidthPx, pageHeightPx, pageId, centerXOnPage, centerYOnPage, placement)
        }
    }

    private suspend fun stageLosslessWebp(sourceUri: Uri, directory: File, noteId: Long): StagedAsset? {
        val job = coroutineContext[Job] ?: return null
        var bitmap: Bitmap? = null
        return try {
            val bounds = applicationContext.contentResolver.openInputStream(sourceUri)?.use { input ->
                decodeBounds(input, job)
            } ?: return null
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSizeFor(bounds.first, bounds.second)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            job.ensureActive()
            val decodedBitmap = applicationContext.contentResolver.openInputStream(sourceUri)?.use { input ->
                BitmapFactory.decodeStream(CancellableInputStream(input, job), null, options)
            } ?: return null
            bitmap = decodedBitmap
            job.ensureActive()
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSLESS
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            stageAsset(directory) { output -> decodedBitmap.compress(format, 100, CancellableOutputStream(output, job)) }
        } catch (error: Throwable) {
            // Throwable: decoding a large bitmap can fail with OutOfMemoryError,
            // which means "cannot import this image". stageAsset has already removed its file.
            if (error is CancellationException) throw error
            Log.e(TAG, "failed to encode clipboard image noteId=$noteId", error)
            null
        } finally {
            bitmap?.recycle()
        }
    }

    private fun decodeBounds(input: InputStream, job: Job): Pair<Int, Int>? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeStream(CancellableInputStream(input, job), null, options)
        return options.outWidth.takeIf { it > 0 }?.let { width ->
            options.outHeight.takeIf { it > 0 }?.let { height -> width to height }
        }
    }

    private fun sampleSizeFor(width: Int, height: Int): Int {
        var sample = 1
        while (width.toLong() / sample * (height.toLong() / sample) > MAX_DECODE_PIXELS) sample *= 2
        return sample
    }

    companion object {
        private const val TAG = "ImageImportService"
        private const val MAX_DECODE_PIXELS = 8_000_000L // 32 MiB at four bytes per pixel.

        fun isValidPageSize(pageWidthPx: Float, pageHeightPx: Float): Boolean = pageWidthPx > 0f && pageHeightPx > 0f
    }
}
