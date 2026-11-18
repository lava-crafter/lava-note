package com.lavacrafter.notes.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.system.Os
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.util.UUID
import kotlin.coroutines.coroutineContext

/** Imports immutable image assets and creates branch-local image placements. */
internal class ImageImportService(
    context: Context,
    private val fileStore: NoteContentFileStore,
    private val sharedContentStore: SharedNoteContentStore,
    private val branchStore: NoteBranchStore,
    private val imageBranchStore: ImageBranchStore,
    private val branchPageContentStore: BranchPageContentStore,
    /** (noteId, floor): one new image ID, see [PageMetadataStore.allocateImageObjectIds]. */
    private val allocateImageObjectId: (Long, Long) -> Long,
) {
    private val applicationContext = context.applicationContext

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
    ): ImageImportResult? = withContext(Dispatchers.IO) {
        if (pageWidthPx <= 0f || pageHeightPx <= 0f) return@withContext null
        val sourceExtension = sharedContentStore.resolveSupportedImageExtension(sourceUri)
        if (assetPolicy == ImageImportAssetPolicy.PRESERVE_SOURCE && sourceExtension == null) {
            Log.w(
                TAG,
                "unsupported source uri=$sourceUri type=${applicationContext.contentResolver.getType(sourceUri)}",
            )
            return@withContext null
        }
        val imageAssetsDir = fileStore.ensureImageAssetsDir(noteId)
        val extension = if (assetPolicy == ImageImportAssetPolicy.CLIPBOARD_LOSSLESS_WEBP) "webp" else requireNotNull(sourceExtension)
        val targetFileName = imageAssetsDir.uniqueFileName("image_${UUID.randomUUID()}.$extension")
        val targetFile = File(imageAssetsDir, targetFileName)
        try {
            if (!materializeAsset(sourceUri, targetFile, noteId, assetPolicy)) return@withContext null

            val dimensions = sharedContentStore.readBitmapDimensions(targetFile)
                ?: run {
                    Log.w(TAG, "unable to decode bounds file=${targetFile.absolutePath}")
                    targetFile.delete()
                    return@withContext null
                }
            val branches = branchStore.ensureBranches(noteId)
            val existingObjects = imageBranchStore.readImageObjects(noteId, branchId)
            val nextId = allocateImageObjectId(noteId, (existingObjects.maxOfOrNull { it.id } ?: 0L) + 1L)
            val targetSize = sharedContentStore.fitImageSize(
                intrinsicWidth = dimensions.first,
                intrinsicHeight = dimensions.second,
                pageWidthPx = pageWidthPx,
                pageHeightPx = pageHeightPx,
            )
            val resolvedPageId = pageId
                ?: branchPageContentStore.loadPageContents(noteId, branchId).getOrNull(pageIndex)?.pageId
                ?: 0L
            val imageObject = ImageObjectData(
                id = nextId,
                pageIndex = pageIndex.coerceAtLeast(0),
                pageId = resolvedPageId,
                sourcePath = "images/$targetFileName",
                xOnPage = ((pageWidthPx - targetSize.first) * 0.5f).coerceAtLeast(0f),
                yOnPage = ((pageHeightPx - targetSize.second) * 0.5f).coerceAtLeast(0f),
                width = targetSize.first,
                height = targetSize.second,
                intrinsicWidth = dimensions.first,
                intrinsicHeight = dimensions.second,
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
                imageBranchStore.writeImageObjects(
                    noteId,
                    branchId,
                    (existingObjects + centeredImageObject).normalizedImageObjects(),
                )
            } catch (error: Throwable) {
                targetFile.delete()
                throw error
            }
            Log.d(
                TAG,
                "success noteId=$noteId branchId=$branchId path=${centeredImageObject.sourcePath} page=${centeredImageObject.pageIndex} size=${centeredImageObject.width}x${centeredImageObject.height}",
            )
            ImageImportResult(imageObject = centeredImageObject, sourcePath = centeredImageObject.sourcePath)
        } catch (error: Throwable) {
            targetFile.delete()
            throw error
        }
    }

    private suspend fun materializeAsset(
        sourceUri: Uri,
        targetFile: File,
        noteId: Long,
        policy: ImageImportAssetPolicy,
    ): Boolean {
        if (policy == ImageImportAssetPolicy.PRESERVE_SOURCE) {
            return copySource(sourceUri, targetFile, noteId)
        }
        if (tryLinkTrustedImmutableSource(sourceUri, targetFile, noteId)) {
            return true
        }
        return writeLosslessWebp(sourceUri, targetFile, noteId)
    }

    private fun tryLinkTrustedImmutableSource(sourceUri: Uri, targetFile: File, noteId: Long): Boolean {
        if (sourceUri.scheme != "file") return false
        val source = sourceUri.path?.let(::File) ?: return false
        return try {
            val canonicalSource = source.canonicalFile
            val trustedImagesDir = fileStore.imageAssetsDir(noteId).canonicalFile
            if (!canonicalSource.isFile || canonicalSource.parentFile != trustedImagesDir || canonicalSource.extension.lowercase() != "webp") return false
            Os.link(canonicalSource.absolutePath, targetFile.absolutePath)
            true
        } catch (_: Throwable) {
            targetFile.delete()
            false
        }
    }

    private suspend fun writeLosslessWebp(sourceUri: Uri, targetFile: File, noteId: Long): Boolean {
        var bitmap: Bitmap? = null
        val temporaryFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        return try {
            val job = coroutineContext[Job] ?: return false
            val bounds = applicationContext.contentResolver.openInputStream(sourceUri)?.use { input ->
                decodeBounds(input, job)
            } ?: return false
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSizeFor(bounds.first, bounds.second)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            job.ensureActive()
            val decodedBitmap = applicationContext.contentResolver.openInputStream(sourceUri)?.use { input ->
                BitmapFactory.decodeStream(CancellableInputStream(input, job), null, options)
            } ?: return false
            bitmap = decodedBitmap
            job.ensureActive()
            if (temporaryFile.exists() && !temporaryFile.delete()) return false
            if (!temporaryFile.createNewFile()) return false
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSLESS
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            val written = FileOutputStream(temporaryFile).use { output ->
                decodedBitmap.compress(format, 100, CancellableOutputStream(output, job))
            }
            job.ensureActive()
            if (!written || sharedContentStore.readBitmapDimensions(temporaryFile) == null) {
                temporaryFile.delete()
                false
            } else if (!temporaryFile.renameTo(targetFile)) {
                temporaryFile.delete()
                false
            } else {
                true
            }
        } catch (error: Throwable) {
            temporaryFile.delete()
            targetFile.delete()
            if (error is CancellationException) throw error
            Log.e(TAG, "failed to encode clipboard image noteId=$noteId", error)
            false
        } finally {
            bitmap?.recycle()
        }
    }

    private suspend fun copySource(sourceUri: Uri, targetFile: File, noteId: Long): Boolean {
        return try {
            val job = coroutineContext[Job] ?: return false
            if (!targetFile.createNewFile()) {
                Log.w(TAG, "refused existing immutable target file=${targetFile.absolutePath}")
                false
            } else {
                val copied = applicationContext.contentResolver.openInputStream(sourceUri)?.use { input ->
                    FileOutputStream(targetFile).use { output ->
                        val buffer = ByteArray(COPY_BUFFER_SIZE)
                        while (true) {
                            job.ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                    true
                } ?: false
                if (!copied) {
                    Log.w(TAG, "cannot open input stream uri=$sourceUri")
                    targetFile.delete()
                }
                copied
            }
        } catch (error: Throwable) {
            targetFile.delete()
            if (error is CancellationException) throw error
            Log.e(TAG, "failed during file copy noteId=$noteId", error)
            false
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

    private class CancellableInputStream(private val delegate: InputStream, private val job: Job) : InputStream() {
        override fun read(): Int {
            job.ensureActive()
            return delegate.read()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            job.ensureActive()
            return delegate.read(buffer, offset, length)
        }

        override fun close() = delegate.close()
    }

    private class CancellableOutputStream(output: java.io.OutputStream, private val job: Job) : FilterOutputStream(output) {
        override fun write(value: Int) {
            job.ensureActive()
            super.write(value)
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            job.ensureActive()
            out.write(buffer, offset, length)
        }
    }

    private companion object {
        const val TAG = "ImageImportService"
        const val MAX_DECODE_PIXELS = 8_000_000L // 32 MiB at four bytes per pixel.
        const val COPY_BUFFER_SIZE = 32 * 1024
    }
}
