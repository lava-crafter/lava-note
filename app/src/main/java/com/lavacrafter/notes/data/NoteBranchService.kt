// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.util.Log
import java.io.File

/** Coordinates complete branch state while the repository owns locking and dispatching. */
internal class NoteBranchService(
    private val fileStore: NoteContentFileStore,
    private val branchStore: NoteBranchStore,
    private val pageMetadataStore: PageMetadataStore,
    private val branchPageStore: BranchPageStore,
    private val markAssetGcPending: (noteId: Long) -> Unit,
) {
    suspend fun list(noteId: Long): List<NoteBranchMeta> = branchStore.ensureBranches(noteId)

    suspend fun createFromActive(noteId: Long, displayName: String): NoteBranchMeta {
        val sourceBranchId = branchStore.activeBranchId(noteId)
        val created = branchStore.createBranchDraft(noteId, displayName, sourceBranchId)
        copyBranchState(noteId, sourceBranchId, created.branchId)
        val committed = branchStore.commitCreatedBranch(noteId, created)
        Log.d(
            TAG,
            "create noteId=$noteId id=${committed.branchId} name=${committed.displayName} sourceBranchId=$sourceBranchId",
        )
        return committed
    }

    suspend fun createEmpty(noteId: Long, displayName: String): NoteBranchMeta {
        val created = branchStore.createBranchDraft(noteId, displayName)
        try {
            branchPageStore.initializeEmpty(noteId, created.branchId, pageMetadataStore.emptyBranchPages(noteId))
        } catch (error: Throwable) {
            fileStore.deleteBranchDir(noteId, created.branchId)
            throw error
        }
        val committed = branchStore.commitCreatedBranch(noteId, created)
        Log.d(TAG, "createEmpty noteId=$noteId id=${committed.branchId} name=${committed.displayName}")
        return committed
    }

    suspend fun rename(noteId: Long, branchId: String, displayName: String): List<NoteBranchMeta> {
        return branchStore.renameBranch(noteId, branchId, displayName)
    }

    suspend fun duplicate(noteId: Long, requestedSourceBranchId: String, displayName: String): NoteBranchMeta {
        val branches = branchStore.ensureBranches(noteId)
        val sourceBranchId = branches.firstOrNull { it.branchId == requestedSourceBranchId }?.branchId
            ?: branchStore.activeBranchId(noteId)
        val created = branchStore.createBranchDraft(noteId, displayName, sourceBranchId)
        copyBranchState(noteId, sourceBranchId, created.branchId)
        val committed = branchStore.commitCreatedBranch(noteId, created)
        Log.d(
            TAG,
            "duplicate noteId=$noteId id=${committed.branchId} name=${committed.displayName} sourceBranchId=$sourceBranchId",
        )
        return committed
    }

    suspend fun delete(noteId: Long, branchId: String): List<NoteBranchMeta> {
        val result = branchStore.deleteBranch(noteId, branchId)
        if (result.deletedBranchId != null) {
            markAssetGcPending(noteId)
            fileStore.deleteBranchDir(noteId, result.deletedBranchId)
        }
        return result.branches
    }

    suspend fun setActive(noteId: Long, branchId: String): List<NoteBranchMeta> {
        return branchStore.setActiveBranch(noteId, branchId)
    }

    /**
     * Copies [sourceBranchId]'s page store into [targetBranchId]'s directory as it is, with its commit
     * log, so page and stroke IDs stay what they are and nothing is decoded. Only the page manifest,
     * which names its branch, is written again (see [BranchPageStore.writeCopiedManifest]). Each file
     * and directory is fsynced before the caller names the branch in the registry.
     */
    private fun copyBranchState(noteId: Long, sourceBranchId: String, targetBranchId: String) {
        val manifest = fileStore.branchPageManifestFile(noteId, sourceBranchId).absoluteFile
        // The manifest and its recovery files (.new, .bak, .tmp): the copy gets one written for it.
        fun isManifest(file: File) = file.parentFile == manifest.parentFile && file.name.startsWith(manifest.name)
        try {
            copyTreeDurably(fileStore.branchDir(noteId, sourceBranchId), fileStore.branchDir(noteId, targetBranchId)) {
                isManifest(it.absoluteFile) || isRedundantPreviousFile(it) ||
                    it.absoluteFile.startsWith(fileStore.branchLegacyRetiredDir(noteId, sourceBranchId).absoluteFile)
            }
            branchPageStore.writeCopiedManifest(noteId, sourceBranchId, targetBranchId)
        } catch (error: Throwable) {
            fileStore.deleteBranchDir(noteId, targetBranchId)
            throw error
        }
    }

    private companion object {
        const val TAG = "NoteBranchService"
    }
}
