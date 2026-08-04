package com.lavacrafter.notes.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.system.Os
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/** Imports immutable image assets and creates branch-local image placements. */
internal class ImageImportService(
    context: Context,
    private val fileStore: NoteContentFileStore,
    private val sharedContentStore: SharedNoteContentStore,
    private val branchStore: NoteBranchStore,
    private val imageBranchStore: ImageBranchStore,
    private val branchPageContentStore: BranchPageContentStore,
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
    ): ImageImportResult? {
        if (pageWidthPx <= 0f || pageHeightPx <= 0f) return null
        val sourceExtension = sharedContentStore.resolveSupportedImageExtension(sourceUri)
        if (assetPolicy == ImageImportAssetPolicy.PRESERVE_SOURCE && sourceExtension == null) {
            Log.w(
                TAG,
                "unsupported source uri=$sourceUri type=${applicationContext.contentResolver.getType(sourceUri)}",
            )
            return null
        }
        val imageAssetsDir = fileStore.ensureImageAssetsDir(noteId)
        val extension = if (assetPolicy == ImageImportAssetPolicy.CLIPBOARD_LOSSLESS_WEBP) "webp" else requireNotNull(sourceExtension)
        val targetFileName = imageAssetsDir.uniqueFileName("image_${UUID.randomUUID()}.$extension")
        val targetFile = File(imageAssetsDir, targetFileName)
        if (!materializeAsset(sourceUri, targetFile, noteId, assetPolicy)) return null

        val dimensions = sharedContentStore.readBitmapDimensions(targetFile) ?: run {
            Log.w(TAG, "unable to decode bounds file=${targetFile.absolutePath}")
            targetFile.delete()
            return null
        }
        val branches = branchStore.ensureBranches(noteId)
        val existingObjects = imageBranchStore.readImageObjects(noteId, branchId)
        val nextId = imageBranchStore.maxPersistedImageObjectId(noteId, branches.map { it.branchId }) + 1L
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
        )
        val centeredImageObject = imageObject.copy(
            xOnPage = ((centerXOnPage ?: pageWidthPx * 0.5f) - targetSize.first * 0.5f)
                .coerceIn(0f, (pageWidthPx - targetSize.first).coerceAtLeast(0f)),
            yOnPage = ((centerYOnPage ?: pageHeightPx * 0.5f) - targetSize.second * 0.5f)
                .coerceIn(0f, (pageHeightPx - targetSize.second).coerceAtLeast(0f)),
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
        return ImageImportResult(imageObject = centeredImageObject, sourcePath = centeredImageObject.sourcePath)
    }

    private fun materializeAsset(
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

    private fun writeLosslessWebp(sourceUri: Uri, targetFile: File, noteId: Long): Boolean {
        var bitmap: Bitmap? = null
        val temporaryFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        return try {
            bitmap = applicationContext.contentResolver.openInputStream(sourceUri)?.use(BitmapFactory::decodeStream)
                ?: return false
            if (!temporaryFile.createNewFile()) return false
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSLESS
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            val written = FileOutputStream(temporaryFile).use { output -> bitmap.compress(format, 100, output) }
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
            Log.e(TAG, "failed to encode clipboard image noteId=$noteId", error)
            temporaryFile.delete()
            targetFile.delete()
            false
        } finally {
            bitmap?.recycle()
        }
    }

    private fun copySource(sourceUri: Uri, targetFile: File, noteId: Long): Boolean {
        return try {
            if (!targetFile.createNewFile()) {
                Log.w(TAG, "refused existing immutable target file=${targetFile.absolutePath}")
                false
            } else {
                val copied = applicationContext.contentResolver.openInputStream(sourceUri)?.use { input ->
                    FileOutputStream(targetFile).use { output -> input.copyTo(output) }
                    true
                } ?: false
                if (!copied) {
                    Log.w(TAG, "cannot open input stream uri=$sourceUri")
                    targetFile.delete()
                }
                copied
            }
        } catch (error: Throwable) {
            Log.e(TAG, "failed during file copy noteId=$noteId", error)
            targetFile.delete()
            false
        }
    }

    private companion object {
        const val TAG = "ImageImportService"
    }
}
