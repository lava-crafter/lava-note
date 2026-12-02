// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.util.Log

/** Coordinates complete branch state while the repository owns locking and dispatching. */
internal class NoteBranchService(
    private val fileStore: NoteContentFileStore,
    private val branchStore: NoteBranchStore,
    private val strokeBranchStore: StrokeBranchStore,
    private val imageBranchStore: ImageBranchStore,
    private val branchPageContentStore: BranchPageContentStore,
    private val branchMathEmbedStore: BranchMathEmbedStore,
    private val pageMetadataStore: PageMetadataStore,
    private val documentLoader: NoteDocumentLoader,
    private val markAssetGcPending: (noteId: Long) -> Unit,
) {
    suspend fun list(noteId: Long): List<NoteBranchMeta> = branchStore.ensureBranches(noteId)

    suspend fun loadContent(noteId: Long, requestedBranchId: String): NoteBranchContent =
        loadContentData(noteId, requestedBranchId).invoke()

    /** Reads the branch now; the returned function builds its ink and needs no lock (#141 PR8). */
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

    private fun copyBranchState(noteId: Long, sourceBranchId: String, targetBranchId: String) {
        try {
            val sourcePages = branchPageContentStore.loadPageContents(noteId, sourceBranchId)
            val allocatedPageIds = pageMetadataStore.allocatePageIds(noteId, sourcePages.size)
            val pageIdMap = sourcePages.mapIndexed { index, page -> page.pageId to allocatedPageIds[index] }.toMap()
            val now = System.currentTimeMillis()
            val targetPages = sourcePages.mapIndexed { index, page ->
                page.copy(
                    pageId = allocatedPageIds[index],
                    pageIndex = index,
                    pageSize = page.pageSize.copy(),
                    background = page.background.copy(params = page.background.params.toMap()),
                    createdAt = now,
                    updatedAt = now,
                )
            }
            val targetIndexByPageId = targetPages.associate { it.pageId to it.pageIndex }
            val strokes = strokeBranchStore.readMergedStrokeData(noteId, sourceBranchId).values.mapNotNull { stroke ->
                val targetPageId = pageIdMap[stroke.pageId] ?: return@mapNotNull null
                stroke.copy(pageId = targetPageId, pageIndex = targetIndexByPageId.getValue(targetPageId))
            }
            val images = imageBranchStore.readImageObjects(noteId, sourceBranchId).mapNotNull { image ->
                val targetPageId = pageIdMap[image.pageId] ?: return@mapNotNull null
                image.copy(pageId = targetPageId, pageIndex = targetIndexByPageId.getValue(targetPageId))
            }
            val mathWidgets = branchMathEmbedStore.remapForBranchCopy(
                widgets = branchMathEmbedStore.readWidgets(noteId, sourceBranchId),
                sourcePages = sourcePages,
                pageIdMap = pageIdMap,
            )

            strokeBranchStore.writeSnapshot(noteId, targetBranchId, strokes)
            imageBranchStore.writeImageObjects(noteId, targetBranchId, images)
            branchMathEmbedStore.writeWidgets(noteId, targetBranchId, mathWidgets)
            branchPageContentStore.savePageContents(noteId, targetBranchId, targetPages)
        } catch (error: Throwable) {
            fileStore.deleteBranchDir(noteId, targetBranchId)
            throw error
        }
    }

    private companion object {
        const val TAG = "NoteBranchService"
    }
}
