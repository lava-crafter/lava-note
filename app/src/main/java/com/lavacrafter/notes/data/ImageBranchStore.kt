// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.util.Log
import java.io.File
import java.io.IOException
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
    private val snapshots = RecoverableCompressedSnapshotStore(proto)

    fun readImageObjects(noteId: Long, branchId: String): List<ImageObjectData> {
        val imageObjectFile = fileStore.branchImageObjectFile(noteId, branchId)
        return when (val result = snapshots.read(imageObjectFile, ImageObjectSnapshot.serializer(), ImageObjectSnapshot::version, setOf(2))) {
            is SnapshotReadResult.Present -> result.value.objects.normalizedImageObjects()
            SnapshotReadResult.Missing -> throw IOException("Missing image state noteId=$noteId branchId=$branchId")
            is SnapshotReadResult.UnsupportedVersion -> throw IOException("Unsupported image state version=${result.version} noteId=$noteId branchId=$branchId")
            is SnapshotReadResult.Unreadable -> throw IOException("Unreadable image state noteId=$noteId branchId=$branchId", result.cause)
        }
    }

    internal fun readImageObjectsForAssetScan(noteId: Long, branchId: String): List<ImageObjectData>? =
        readImageObjectsForAssetScan(fileStore.branchImageObjectFile(noteId, branchId))

    /** As [readImageObjectsForAssetScan], from [imageObjectFile] wherever it is (a retired legacy file). */
    internal fun readImageObjectsForAssetScan(imageObjectFile: File): List<ImageObjectData>? {
        return when (val result = snapshots.read(imageObjectFile, ImageObjectSnapshot.serializer(), ImageObjectSnapshot::version, setOf(2))) {
            is SnapshotReadResult.Present -> result.value.objects
            SnapshotReadResult.Missing -> null
            else -> {
                Log.w(TAG, "asset scan skipped unreadable image state file=$imageObjectFile result=$result")
                null
            }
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
        snapshots.write(imageObjectFile, ImageObjectSnapshot.serializer(), snapshot)
    }
}

internal fun List<ImageObjectData>.normalizedImageObjects(): List<ImageObjectData> {
    return asSequence()
        .filter { imageObject ->
            imageObject.id > 0L &&
                imageObject.sourcePath.isNotBlank() &&
                imageObject.pageId > 0L &&
                imageObject.pageIndex >= 0 &&
                imageObject.width > 0f &&
                imageObject.height > 0f &&
                imageObject.xOnPage.isFinite() &&
                imageObject.yOnPage.isFinite() &&
                imageObject.width.isFinite() &&
                imageObject.height.isFinite()
        }
        .map { image -> if (image.crop.isValid()) image else image.copy(crop = ImageCropRect()) }
        .sortedWith(compareBy<ImageObjectData> { it.pageIndex }.thenBy { it.id })
        .toList()
}
