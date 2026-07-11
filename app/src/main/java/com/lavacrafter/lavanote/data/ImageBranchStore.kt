package com.lavacrafter.notes.data

import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf

@OptIn(ExperimentalSerializationApi::class)
class ImageBranchStore(
    private val fileStore: NoteContentFileStore,
    private val proto: ProtoBuf,
) {
    private companion object {
        const val TAG = "ImageBranchStore"
    }

    fun readImageObjects(noteId: Long, branchId: String): List<ImageObjectData> {
        val imageObjectFile = fileStore.branchImageObjectFile(noteId, branchId)
        if (!imageObjectFile.exists()) {
            return emptyList()
        }
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(imageObjectFile))).use { input ->
                val bytes = input.readBytes()
                val snapshot = proto.decodeFromByteArray(ImageObjectSnapshot.serializer(), bytes)
                snapshot.objects.normalizedImageObjects()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "readImageObjects failed noteId=$noteId branchId=$branchId", t)
            emptyList()
        }
    }

    internal fun readImageObjectsForAssetScan(noteId: Long, branchId: String): List<ImageObjectData>? {
        val imageObjectFile = fileStore.branchImageObjectFile(noteId, branchId)
        if (!imageObjectFile.exists()) {
            return emptyList()
        }
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(imageObjectFile))).use { input ->
                val snapshot = proto.decodeFromByteArray(ImageObjectSnapshot.serializer(), input.readBytes())
                if (snapshot.version != 2) {
                    Log.w(TAG, "asset scan skipped unsupported image state version=${snapshot.version} noteId=$noteId branchId=$branchId")
                    null
                } else {
                    snapshot.objects
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "asset scan failed reading image state noteId=$noteId branchId=$branchId", t)
            null
        }
    }

    fun writeImageObjects(noteId: Long, branchId: String, imageObjects: List<ImageObjectData>) {
        fileStore.ensureNoteDir(noteId)
        fileStore.ensureBranchDir(noteId, branchId)
        writeImageObjectSnapshotAtomically(
            imageObjectFile = fileStore.branchImageObjectFile(noteId, branchId),
            snapshot = ImageObjectSnapshot(objects = imageObjects.normalizedImageObjects()),
        )
        Log.d(TAG, "writeImageObjects noteId=$noteId branchId=$branchId images=${imageObjects.size}")
    }

    fun copyImageObjects(noteId: Long, sourceBranchId: String, targetBranchId: String) {
        writeImageObjects(noteId, targetBranchId, readImageObjects(noteId, sourceBranchId))
    }

    fun initializeEmptyBranchImages(noteId: Long, branchId: String) {
        writeImageObjects(noteId, branchId, emptyList())
    }

    fun deletePageElements(noteId: Long, branchId: String, pageId: Long) {
        val existing = readImageObjectsForAssetScan(noteId, branchId)
            ?: throw IOException("Unable to delete page images because image state is unreadable")
        writeImageObjects(
            noteId,
            branchId,
            existing.filterNot { it.pageId == pageId },
        )
    }

    fun copyPageElements(
        noteId: Long,
        branchId: String,
        sourcePageId: Long,
        targetPageId: Long,
        targetPageIndex: Int,
        nextImageObjectId: () -> Long,
    ) {
        val existing = readImageObjects(noteId, branchId)
        val copied = existing.filter { it.pageId == sourcePageId }.map { image ->
            image.copy(
                id = nextImageObjectId(),
                pageId = targetPageId,
                pageIndex = targetPageIndex,
            )
        }
        writeImageObjects(noteId, branchId, existing + copied)
    }

    fun maxPersistedImageObjectId(noteId: Long, branchIds: List<String>): Long {
        return branchIds
            .asSequence()
            .flatMap { branchId -> readImageObjects(noteId, branchId).asSequence() }
            .maxOfOrNull { it.id } ?: 0L
    }

    private fun writeImageObjectSnapshotAtomically(imageObjectFile: File, snapshot: ImageObjectSnapshot) {
        val parentFile = imageObjectFile.parentFile ?: throw IOException("image object file missing parent directory")
        val tempFile = File(parentFile, "image_objects.bin.tmp")
        val backupFile = File(parentFile, "image_objects.bin.bak")

        if (backupFile.exists() && !backupFile.delete()) {
            throw IOException("Unable to clear stale image object backup")
        }

        GZIPOutputStream(BufferedOutputStream(FileOutputStream(tempFile))).use { outputStream ->
            outputStream.write(proto.encodeToByteArray(ImageObjectSnapshot.serializer(), snapshot))
            outputStream.flush()
        }

        var replacedSnapshot = false
        try {
            if (imageObjectFile.exists() && !imageObjectFile.renameTo(backupFile)) {
                throw IOException("Unable to back up existing image object snapshot")
            }
            if (!tempFile.renameTo(imageObjectFile)) {
                throw IOException("Unable to replace image object snapshot")
            }
            replacedSnapshot = true
        } catch (exception: Exception) {
            if (exception is java.util.concurrent.CancellationException) {
                throw exception
            }
            if (replacedSnapshot) {
                imageObjectFile.delete()
                if (backupFile.exists()) {
                    backupFile.renameTo(imageObjectFile)
                }
            }
            throw exception
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
            if (backupFile.exists() && replacedSnapshot) {
                backupFile.delete()
            }
        }
    }
}
