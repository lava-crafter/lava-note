// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.MathWidget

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

    /**
     * [pages]: the branch's current page list, which the caller read; [pageContents] replaces it.
     * With [quarantineDropped], the legacy strokes, images and math of pages the new list drops
     * go to quarantine right away, as the page store drops them when it takes the list; otherwise
     * they wait for the next reconciliation. The page store would otherwise show such a page empty
     * if a later save listed it again, while the legacy files still held its content.
     */
    fun savePageContents(
        noteId: Long,
        branchId: String,
        pages: List<PageContentData>,
        pageContents: List<PageContentData>,
        quarantineDropped: Boolean,
    ): PageListChange<Unit> {
        if (assetPathsDropped(pages.backgroundAssetPaths(), pageContents.backgroundAssetPaths())) markAssetGcPending(noteId)
        val written = branchPageContentStore.savePageContents(noteId, branchId, pageContents)
        val keptIds = written.mapTo(hashSetOf(), PageContentData::pageId)
        if (!quarantineDropped || pages.all { it.pageId in keptIds }) return PageListChange(Unit, written)
        return PageListChange(Unit, branchContentMutationCoordinator.loadAndReconcile(noteId, branchId).pages)
    }

    fun loadPageDefaults(noteId: Long): NotePageDefaults = sharedContentStore.readPageDefaults(noteId)

    fun updatePageDefaults(noteId: Long, defaults: NotePageDefaults) {
        sharedContentStore.writePageDefaults(noteId, defaults)
    }

    /** [pages]: the branch's current page list, which the caller read. */
    fun addStandardPage(
        noteId: Long,
        branchId: String,
        pages: List<PageContentData>,
        insertAtPageIndex: Int?,
    ): PageListChange<PageOperationResult> {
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
        val written = branchPageContentStore.savePageContents(noteId, branchId, updated)
        return PageListChange(PageOperationResult(updated, page.pageId), written)
    }

    /** [pages]: the branch's current page list, which the caller read. Null result: [pageId] is not in it. */
    fun movePage(
        noteId: Long,
        branchId: String,
        pages: List<PageContentData>,
        pageId: Long,
        targetPageIndex: Int,
    ): PageListChange<PageOperationResult?> {
        val sourceIndex = pages.indexOfFirst { it.pageId == pageId }
        if (sourceIndex < 0) return PageListChange(null, null)
        val reordered = pages.toMutableList()
        val page = reordered.removeAt(sourceIndex)
        reordered.add(targetPageIndex.coerceIn(0, reordered.size), page)
        val updated = reordered.withDerivedPageIndexes()
        val written = branchPageContentStore.savePageContents(noteId, branchId, updated)
        return PageListChange(PageOperationResult(updated, pageId), written)
    }

    /** As [movePage]. */
    suspend fun deletePage(
        noteId: Long,
        branchId: String,
        pages: List<PageContentData>,
        pageId: Long,
    ): PageListChange<PageOperationResult?> {
        if (pages.none { it.pageId == pageId }) return PageListChange(null, null)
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
        val written = branchContentMutationCoordinator.deletePage(noteId, branchId, pageId, updated)
        return PageListChange(PageOperationResult(updated, pageId), written)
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

/**
 * A page-list change: its [result], and [written], the page list as the legacy files now hold it,
 * for the page store to take; null when nothing was written.
 */
internal data class PageListChange<out T>(val result: T, val written: List<PageContentData>?)

/**
 * An image or math change: its [result], and the new content of each page it changed, by page ID,
 * for the page store to take; null (or empty) when it wrote nothing there.
 */
internal data class PageContentChange<out T>(
    val result: T,
    val images: Map<Long, List<ImageObjectData>>? = null,
    val math: Map<Long, List<MathWidget>>? = null,
)

/** A page copy: its result, the source page, and each copied stroke's new ID by source ID. */
internal data class CopiedPage(val result: PageOperationResult, val sourcePageId: Long, val strokeIds: Map<Int, Int>)

private fun List<PageContentData>.withDerivedPageIndexes(): List<PageContentData> =
    mapIndexed { index, page -> page.copy(pageIndex = index) }
