// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.util.Log
import java.io.File

/** Coordinates complete branch state while the repository owns locking and dispatching. */
internal class NoteBranchService(
    private val fileStore: NoteContentFileStore,
    private val branchStore: NoteBranchStore,
    private val strokeBranchStore: StrokeBranchStore,
    private val imageBranchStore: ImageBranchStore,
    private val branchPageContentStore: BranchPageContentStore,
    private val branchMathEmbedStore: BranchMathEmbedStore,
    private val documentLoader: NoteDocumentLoader,
    private val branchPageStore: BranchPageStore,
    private val markAssetGcPending: (noteId: Long) -> Unit,
) {
    suspend fun list(noteId: Long): List<NoteBranchMeta> = branchStore.ensureBranches(noteId)

    suspend fun loadContent(noteId: Long, requestedBranchId: String): NoteBranchContent =
        loadContentData(noteId, requestedBranchId).invoke()

    /** Reads the branch now; the returned function builds its ink and needs no lock. */
    suspend fun loadContentData(noteId: Long, requestedBranchId: String): () -> NoteBranchContent {
        val branches = branchStore.ensureBranches(noteId)
        val branchId = branches.firstOrNull { it.branchId == requestedBranchId }?.branchId
            ?: branches.first { it.isActive }.branchId
        val read = documentLoader.loadData(noteId, branchId, branches)
        return {
            val loaded = read.build()
            NoteBranchContent(
                branchId = branchId,
                pageContents = loaded.pageContents,
                strokes = loaded.strokes,
                mathWidgets = loaded.mathWidgets,
                imageObjects = loaded.imageObjects,
                pendingOperationCount = loaded.pendingOperationCount,
            )
        }
    }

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
            branchPageContentStore.initializeEmptyBranch(noteId, created.branchId)
            strokeBranchStore.initializeEmptyBranch(noteId, created.branchId)
            imageBranchStore.initializeEmptyBranchImages(noteId, created.branchId)
            branchMathEmbedStore.initializeEmptyBranch(noteId, created.branchId)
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
     * Copies [sourceBranchId]'s files into [targetBranchId]'s directory as they are: the legacy
     * files and the page store with its commit log, so page and stroke IDs stay what they are and
     * nothing is decoded. Only the page manifest, which names its branch, is written again (see
     * [BranchPageStore.writeCopiedManifest]). Each file and directory is fsynced before the caller
     * names the branch in the registry. The caller has brought the source's page store up to date
     * (no pending marker).
     */
    private fun copyBranchState(noteId: Long, sourceBranchId: String, targetBranchId: String) {
        val markers = setOf(
            fileStore.branchPageLegacySyncFile(noteId, sourceBranchId).absoluteFile,
            fileStore.branchLegacyCompactionFile(noteId, sourceBranchId).absoluteFile,
        )
        val manifest = fileStore.branchPageManifestFile(noteId, sourceBranchId).absoluteFile
        val withPageStore = manifest.isFile
        if (withPageStore) {
            check(markers.none(File::exists)) { "Pending page-store write in branch to copy noteId=$noteId branchId=$sourceBranchId" }
        }
        // The manifest and its recovery files (.new, .bak, .tmp): the copy gets one written for it.
        fun isManifest(file: File) = file.parentFile == manifest.parentFile && file.name.startsWith(manifest.name)
        try {
            copyTreeDurably(fileStore.branchDir(noteId, sourceBranchId), fileStore.branchDir(noteId, targetBranchId)) {
                it.absoluteFile in markers || isManifest(it.absoluteFile) || isRedundantPreviousFile(it)
            }
            if (withPageStore) branchPageStore.writeCopiedManifest(noteId, sourceBranchId, targetBranchId)
        } catch (error: Throwable) {
            fileStore.deleteBranchDir(noteId, targetBranchId)
            throw error
        }
    }

    private companion object {
        const val TAG = "NoteBranchService"
    }
}
