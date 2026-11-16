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
    private val assetGarbageCollector: NoteAssetGarbageCollector,
    private val strokeManager: StrokeManager,
) {
    fun loadPageContents(noteId: Long, branchId: String): List<PageContentData> =
        branchPageContentStore.loadPageContents(noteId, branchId)

    suspend fun savePageContents(noteId: Long, branchId: String, pageContents: List<PageContentData>) {
        branchPageContentStore.savePageContents(noteId, branchId, pageContents)
        collectUnreferencedAssets(noteId)
    }

    fun loadPageDefaults(noteId: Long): NotePageDefaults = sharedContentStore.readPageDefaults(noteId)

    fun updatePageDefaults(noteId: Long, defaults: NotePageDefaults) {
        sharedContentStore.writePageDefaults(noteId, defaults)
    }

    fun addStandardPage(noteId: Long, branchId: String, insertAtPageIndex: Int?): PageOperationResult {
        val pages = branchPageContentStore.loadPageContents(noteId, branchId)
        val defaults = sharedContentStore.readPageDefaults(noteId)
        val index = (insertAtPageIndex ?: pages.size).coerceIn(0, pages.size)
        val now = System.currentTimeMillis()
        val page = PageContentData(
            pageId = pageMetadataStore.allocatePageIds(noteId, 1).single(),
            pageKind = NotePageKind.STANDARD,
            pageSize = defaults.defaultPageSize.copy(),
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
        branchContentMutationCoordinator.deletePage(noteId, branchId, pageId, updated)
        collectUnreferencedAssets(noteId)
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
        var nextImageId = imageBranchStore.maxPersistedImageObjectId(noteId, branchIds) + 1L
        val strokeIds = branchContentMutationCoordinator.copyPage(
            noteId, branchId, pageId, copiedPage, updated,
            nextStrokeId = { nextStrokeId++ },
            nextImageId = { nextImageId++ },
        )
        strokeManager.ensureNextIdAtLeast(nextStrokeId)
        return CopiedPage(PageOperationResult(updated, copiedPage.pageId), pageId, strokeIds)
    }

    suspend fun saveImageObjects(noteId: Long, branchId: String, imageObjects: List<ImageObjectData>) {
        val pages = branchPageContentStore.loadPageContents(noteId, branchId)
        imageBranchStore.writeImageObjects(
            noteId,
            branchId,
            imageObjects.map { image ->
                val pageId = image.pageId.takeIf { it > 0L } ?: pages.getOrNull(image.pageIndex)?.pageId ?: 0L
                image.copy(pageId = pageId)
            },
        )
        collectUnreferencedAssets(noteId)
    }

    private suspend fun collectUnreferencedAssets(noteId: Long) {
        assetGarbageCollector.collect(noteId, branchStore.ensureBranches(noteId).map(NoteBranchMeta::branchId))
    }
}

/** A page copy: its result, the source page, and each copied stroke's new ID by source ID. */
internal data class CopiedPage(val result: PageOperationResult, val sourcePageId: Long, val strokeIds: Map<Int, Int>)

private fun List<PageContentData>.withDerivedPageIndexes(): List<PageContentData> =
    mapIndexed { index, page -> page.copy(pageIndex = index) }
