// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import com.lavacrafter.notes.manager.StrokeManager

/** Performs branch-local page changes; the repository supplies locking and dispatching. */
internal class NotePageService(
    private val branchStore: NoteBranchStore,
    private val strokeBranchStore: StrokeBranchStore,
    private val imageBranchStore: ImageBranchStore,
    private val sharedContentStore: SharedNoteContentStore,
    private val pageMetadataStore: PageMetadataStore,
    private val branchPageContentStore: BranchPageContentStore,
    private val branchContentMutationCoordinator: BranchContentMutationCoordinator,
    /** Records that an asset may have lost its last reference; the GC runs when the note unloads. */
    private val markAssetGcPending: (noteId: Long) -> Unit,
    /** (noteId, count, floor): see [PageMetadataStore.allocateImageObjectIds]. */
    private val allocateImageObjectIds: (Long, Int, Long) -> List<Long>,
    private val strokeManager: StrokeManager,
) {
    fun loadPageContents(noteId: Long, branchId: String): List<PageContentData> =
        branchPageContentStore.loadPageContents(noteId, branchId)

    suspend fun savePageContents(noteId: Long, branchId: String, pageContents: List<PageContentData>) {
        val before = runCatching { branchPageContentStore.loadPageContents(noteId, branchId) }.getOrNull()
        if (before == null || assetPathsDropped(before.backgroundAssetPaths(), pageContents.backgroundAssetPaths())) {
            markAssetGcPending(noteId)
        }
        branchPageContentStore.savePageContents(noteId, branchId, pageContents)
    }

    fun loadPageDefaults(noteId: Long): NotePageDefaults = sharedContentStore.readPageDefaults(noteId)

    fun updatePageDefaults(noteId: Long, defaults: NotePageDefaults) {
        sharedContentStore.writePageDefaults(noteId, defaults)
    }

    fun addStandardPage(noteId: Long, branchId: String, insertAtPageIndex: Int?): PageOperationResult {
        val pages = branchPageContentStore.loadPageContents(noteId, branchId)
        val defaults = sharedContentStore.readPageDefaults(noteId)
        val index = (insertAtPageIndex ?: pages.size).coerceIn(0, pages.size)
        // The note is as wide as its widest page, and narrower pages are centred in that width, so a
        // page wider than its neighbours (a default page after PDF pages) lets scrolling drift
        // sideways. A new page therefore takes the size of the page before it; only a first page
        // uses the default size.
        val pageSize = pages.getOrNull(index - 1)?.pageSize ?: defaults.defaultPageSize
        val now = System.currentTimeMillis()
        val page = PageContentData(
            pageId = pageMetadataStore.allocatePageIds(noteId, 1).single(),
            pageKind = NotePageKind.STANDARD,
            pageSize = pageSize.copy(),
            background = defaults.defaultBackground.copy(params = defaults.defaultBackground.params.toMap()),
            createdAt = now,
            updatedAt = now,
        )
        val updated = (pages.take(index) + page + pages.drop(index)).withDerivedPageIndexes()
        branchPageContentStore.savePageContents(noteId, branchId, updated)
        return PageOperationResult(updated, page.pageId)
    }

    fun movePage(noteId: Long, branchId: String, pageId: Long, targetPageIndex: Int): PageOperationResult? {
        val pages = branchPageContentStore.loadPageContents(noteId, branchId)
        val sourceIndex = pages.indexOfFirst { it.pageId == pageId }
        if (sourceIndex < 0) return null
        val reordered = pages.toMutableList()
        val page = reordered.removeAt(sourceIndex)
        reordered.add(targetPageIndex.coerceIn(0, reordered.size), page)
        val updated = reordered.withDerivedPageIndexes()
        branchPageContentStore.savePageContents(noteId, branchId, updated)
        return PageOperationResult(updated, pageId)
    }

    suspend fun deletePage(noteId: Long, branchId: String, pageId: Long): PageOperationResult? {
        val pages = branchPageContentStore.loadPageContents(noteId, branchId)
        if (pages.none { it.pageId == pageId }) return null
        val remaining = pages.filterNot { it.pageId == pageId }.toMutableList()
        if (remaining.isEmpty()) {
            val defaults = sharedContentStore.readPageDefaults(noteId)
            val now = System.currentTimeMillis()
            remaining += PageContentData(
                pageId = pageMetadataStore.allocatePageIds(noteId, 1).single(),
                pageKind = NotePageKind.STANDARD,
                pageSize = defaults.defaultPageSize.copy(),
                background = defaults.defaultBackground.copy(params = defaults.defaultBackground.params.toMap()),
                createdAt = now,
                updatedAt = now,
            )
        }
        val updated = remaining.withDerivedPageIndexes()
        markAssetGcPending(noteId)
        branchContentMutationCoordinator.deletePage(noteId, branchId, pageId, updated)
        return PageOperationResult(updated, pageId)
    }

    suspend fun copyPage(noteId: Long, branchId: String, pageId: Long, insertAtPageIndex: Int?): CopiedPage? {
        val pages = branchPageContentStore.loadPageContents(noteId, branchId)
        val sourceIndex = pages.indexOfFirst { it.pageId == pageId }
        if (sourceIndex < 0) return null
        val targetIndex = (insertAtPageIndex ?: sourceIndex + 1).coerceIn(0, pages.size)
        val now = System.currentTimeMillis()
        val copiedPage = pages[sourceIndex].copy(
            pageId = pageMetadataStore.allocatePageIds(noteId, 1).single(),
            pageIndex = targetIndex,
            createdAt = now,
            updatedAt = now,
            pageSize = pages[sourceIndex].pageSize.copy(),
            background = pages[sourceIndex].background.copy(params = pages[sourceIndex].background.params.toMap()),
        )
        val updated = (pages.take(targetIndex) + copiedPage + pages.drop(targetIndex)).withDerivedPageIndexes()
        val branchIds = branchStore.ensureBranches(noteId).map(NoteBranchMeta::branchId)
        var nextStrokeId = strokeBranchStore.maxPersistedStrokeId(noteId, branchIds) + 1
        val strokeIds = branchContentMutationCoordinator.copyPage(
            noteId, branchId, pageId, copiedPage, updated,
            nextStrokeId = { nextStrokeId++ },
            allocateImageIds = { count, floor -> allocateImageObjectIds(noteId, count, floor) },
        )
        strokeManager.ensureNextIdAtLeast(nextStrokeId)
        return CopiedPage(PageOperationResult(updated, copiedPage.pageId), pageId, strokeIds)
    }

    /** [previous]: the branch's images before this save, when the caller has already read them. */
    suspend fun saveImageObjects(
        noteId: Long,
        branchId: String,
        imageObjects: List<ImageObjectData>,
        previous: List<ImageObjectData>? = null,
    ) {
        val before = previous ?: runCatching { imageBranchStore.readImageObjects(noteId, branchId) }.getOrNull()
        // Moving, resizing or cropping keeps every source path; only a path that disappears can free an asset.
        if (before == null || assetPathsDropped(before.map { it.sourcePath }, imageObjects.map { it.sourcePath })) {
            markAssetGcPending(noteId)
        }
        val pages = branchPageContentStore.loadPageContents(noteId, branchId)
        imageBranchStore.writeImageObjects(
            noteId,
            branchId,
            imageObjects.map { image ->
                val pageId = image.pageId.takeIf { it > 0L } ?: pages.getOrNull(image.pageIndex)?.pageId ?: 0L
                image.copy(pageId = pageId)
            },
        )
    }
}

private fun List<PageContentData>.backgroundAssetPaths(): List<String?> = map { it.background.assetPath }

/** Whether a non-blank path present before is absent after. */
private fun assetPathsDropped(before: List<String?>, after: List<String?>): Boolean {
    val remaining = after.filterNotNull().toSet()
    return before.any { !it.isNullOrBlank() && it !in remaining }
}

/** A page copy: its result, the source page, and each copied stroke's new ID by source ID. */
internal data class CopiedPage(val result: PageOperationResult, val sourcePageId: Long, val strokeIds: Map<Int, Int>)

private fun List<PageContentData>.withDerivedPageIndexes(): List<PageContentData> =
    mapIndexed { index, page -> page.copy(pageIndex = index) }
