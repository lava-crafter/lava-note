package com.lavacrafter.notes.data

import android.content.Context
import android.net.Uri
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
    ): ImageImportResult? {
        if (pageWidthPx <= 0f || pageHeightPx <= 0f) return null
        val extension = sharedContentStore.resolveSupportedImageExtension(sourceUri) ?: run {
            Log.w(
                TAG,
                "unsupported source uri=$sourceUri type=${applicationContext.contentResolver.getType(sourceUri)}",
            )
            return null
        }
        val imageAssetsDir = fileStore.ensureImageAssetsDir(noteId)
        val targetFileName = imageAssetsDir.uniqueFileName("image_${UUID.randomUUID()}.$extension")
        val targetFile = File(imageAssetsDir, targetFileName)
        if (!copySource(sourceUri, targetFile, noteId)) return null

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
        imageBranchStore.writeImageObjects(
            noteId,
            branchId,
            (existingObjects + imageObject).normalizedImageObjects(),
        )
        Log.d(
            TAG,
            "success noteId=$noteId branchId=$branchId path=${imageObject.sourcePath} page=${imageObject.pageIndex} size=${imageObject.width}x${imageObject.height}",
        )
        return ImageImportResult(imageObject = imageObject, sourcePath = imageObject.sourcePath)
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
