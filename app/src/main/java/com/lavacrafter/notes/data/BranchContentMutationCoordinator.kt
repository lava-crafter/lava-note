// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.nextMathWidgetId
import com.lavacrafter.notes.math.notePageIndexForCanvas
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import java.io.IOException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf

/** Coordinates branch-owned snapshots; page metadata is the visibility commit point. */
@OptIn(ExperimentalSerializationApi::class)
internal class BranchContentMutationCoordinator(
    private val pages: BranchPageContentStore,
    private val strokes: StrokeBranchStore,
    private val images: ImageBranchStore,
    private val math: BranchMathEmbedStore,
    /** Receives content that reconciliation removes; null only in tests that do not care. */
    private val quarantine: NoteQuarantine? = null,
    private val proto: ProtoBuf = ProtoBuf,
) {
    internal data class Snapshot(
        val pages: List<PageContentData>,
        val strokes: List<StrokeData>,
        val images: List<ImageObjectData>,
        val mathWidgets: List<MathWidget>,
    )

    fun loadAndReconcile(noteId: Long, branchId: String): Snapshot {
        val rawPages = pages.readPageContentsStrict(noteId, branchId)
        val rawStrokes = strokes.readMergedStrokeData(noteId, branchId).values.toList()
        val rawImages = images.readImageObjects(noteId, branchId)
        val rawMath = math.readWidgets(noteId, branchId)
        val normalizedPages = pages.refreshPdfPageDimensionsIfNeeded(
            noteId,
            rawPages.mapIndexed { index, page -> page.copy(pageIndex = index) },
        )
        val resolver = PageResolver(normalizedPages)
        val normalizedStrokes = rawStrokes.mapNotNull(resolver::resolve)
        val normalizedImages = rawImages.mapNotNull(resolver::resolve)
        val normalizedMath = rawMath.mapNotNull(resolver::resolve)
        // No reconciliation write happens before all four snapshots were read successfully, and
        // none before the content it removes is safely in quarantine.
        quarantineOrphans(
            noteId, branchId,
            orphanStrokes = normalizedStrokes.mapTo(hashSetOf(), StrokeData::id).let { kept -> rawStrokes.filterNot { it.id in kept } },
            orphanImages = normalizedImages.mapTo(hashSetOf(), ImageObjectData::id).let { kept -> rawImages.filterNot { it.id in kept } },
            orphanMath = normalizedMath.mapTo(hashSetOf(), MathWidget::id).let { kept -> rawMath.filterNot { it.id in kept } },
        )
        if (normalizedPages != rawPages) pages.savePageContents(noteId, branchId, normalizedPages)
        if (normalizedStrokes != rawStrokes) strokes.writeSnapshot(noteId, branchId, normalizedStrokes)
        if (normalizedImages != rawImages) images.writeImageObjects(noteId, branchId, normalizedImages)
        if (normalizedMath != rawMath) math.writeWidgets(noteId, branchId, normalizedMath)
        return Snapshot(normalizedPages, normalizedStrokes, normalizedImages, normalizedMath)
    }

    /** [branchId]'s page list as [loadAndReconcile] hands it to the page store. Reads only. */
    fun readPages(noteId: Long, branchId: String): List<PageContentData> =
        pages.refreshPdfPageDimensionsIfNeeded(
            noteId,
            pages.readPageContentsStrict(noteId, branchId).mapIndexed { index, page -> page.copy(pageIndex = index) },
        )

    /**
     * [branchId]'s images by page, as [loadAndReconcile] hands them to the page store, in the same
     * order. Reads only: an incremental mirror writes exactly what a rebuild would.
     */
    fun readPageImages(noteId: Long, branchId: String): Map<Long, List<ImageObjectData>> {
        val resolver = PageResolver(pages.readPageContentsStrict(noteId, branchId))
        return images.readImageObjects(noteId, branchId).mapNotNull(resolver::resolve).groupBy(ImageObjectData::pageId)
    }

    /** As [readPageImages], for math. Widgets that resolve to no page (workspace ones) are left out. */
    fun readPageMath(noteId: Long, branchId: String): Map<Long, List<MathWidget>> {
        val resolver = PageResolver(pages.readPageContentsStrict(noteId, branchId))
        return math.readWidgets(noteId, branchId).mapNotNull(resolver::resolve).groupBy { requireNotNull(it.notePageId) }
    }

    /**
     * [images] by page of [pageList], as a rebuild hands them to the page store: each on the page
     * it resolves to, then normalized; images on no page are left out. Resolving comes first, so an
     * image that names its page only by index keeps it.
     */
    fun imagesByPage(pageList: List<PageContentData>, images: List<ImageObjectData>): Map<Long, List<ImageObjectData>> {
        val resolver = PageResolver(pageList)
        return images.mapNotNull(resolver::resolve).normalizedImageObjects().groupBy(ImageObjectData::pageId)
    }

    /** As [imagesByPage], for math. Widgets on no page (workspace ones) are left out. */
    fun mathByPage(pageList: List<PageContentData>, widgets: List<MathWidget>): Map<Long, List<MathWidget>> {
        val resolver = PageResolver(pageList)
        return widgets.mapNotNull(resolver::resolve).groupBy { requireNotNull(it.notePageId) }
    }

    /** [branchId]'s legacy images by page of [pageList]; for a branch without a page store. */
    fun readLegacyImagesByPage(noteId: Long, branchId: String, pageList: List<PageContentData>): Map<Long, List<ImageObjectData>> =
        imagesByPage(pageList, images.readImageObjects(noteId, branchId))

    /** Every image in [branchId]'s legacy file. */
    fun readLegacyImages(noteId: Long, branchId: String): List<ImageObjectData> = images.readImageObjects(noteId, branchId)

    /** As [readLegacyImagesByPage], for math. */
    fun readLegacyMathByPage(noteId: Long, branchId: String, pageList: List<PageContentData>): Map<Long, List<MathWidget>> =
        mathByPage(pageList, math.readWidgets(noteId, branchId))

    /**
     * Writes [branchId]'s legacy images with those on [byPage]'s pages replaced by [byPage]'s.
     * Which page an image is on is decided by [pageList], the list the change was computed
     * from; every other image, one on no page included, stays as it is. [current] is the legacy
     * file's content, for a caller that has read it already.
     */
    fun writeLegacyImagePages(
        noteId: Long,
        branchId: String,
        pageList: List<PageContentData>,
        byPage: Map<Long, List<ImageObjectData>>,
        current: List<ImageObjectData> = images.readImageObjects(noteId, branchId),
    ) {
        val resolver = PageResolver(pageList)
        val kept = current.filterNot { resolver.resolve(it)?.pageId in byPage.keys }
        images.writeImageObjects(noteId, branchId, kept + byPage.values.flatten())
    }

    /** As [writeLegacyImagePages], for the branch's math; of the widgets it keeps, those failing [keep] go too. */
    fun writeLegacyMathPages(
        noteId: Long,
        branchId: String,
        pageList: List<PageContentData>,
        byPage: Map<Long, List<MathWidget>>,
        keep: (MathWidget) -> Boolean = { true },
    ) {
        val resolver = PageResolver(pageList)
        val kept = math.readWidgets(noteId, branchId).filter { keep(it) && resolver.resolve(it)?.notePageId !in byPage.keys }
        math.writeWidgets(noteId, branchId, kept + byPage.values.flatten())
    }

    /**
     * True when a stroke, image or math widget of [branchId] belongs to [pageId] as
     * [loadAndReconcile] would assign it. Reads only: no orphan is quarantined and nothing is
     * rewritten, so a caller may ask before it starts a mirrored mutation.
     */
    fun pageHasContent(noteId: Long, branchId: String, pageId: Long): Boolean {
        val resolver = PageResolver(pages.readPageContentsStrict(noteId, branchId))
        return strokes.readMergedStrokeData(noteId, branchId).values.any { resolver.resolve(it)?.pageId == pageId } ||
            images.readImageObjects(noteId, branchId).any { resolver.resolve(it)?.pageId == pageId } ||
            math.readWidgets(noteId, branchId).any { resolver.resolve(it)?.notePageId == pageId }
    }

    /** Assigns content to a page of [pageList] (in order; indexes are derived) or to none. */
    private class PageResolver(pageList: List<PageContentData>) {
        private val pageIds = pageList.map(PageContentData::pageId)
        private val indexById = pageIds.withIndex().associate { (index, id) -> id to index }

        private fun pageIdOf(pageId: Long, pageIndex: Int): Long? {
            // A positive page ID is authoritative.  Falling back to its former visual index
            // would attach orphaned content to whichever page later occupies that index.
            if (pageId > 0L) return pageId.takeIf(indexById::containsKey)
            return pageIds.getOrNull(pageIndex)
        }

        fun resolve(stroke: StrokeData): StrokeData? {
            val pageId = pageIdOf(stroke.pageId, stroke.pageIndex) ?: return null
            return stroke.copy(pageId = pageId, pageIndex = indexById.getValue(pageId))
        }

        fun resolve(image: ImageObjectData): ImageObjectData? {
            val pageId = pageIdOf(image.pageId, image.pageIndex) ?: return null
            return image.copy(pageId = pageId, pageIndex = indexById.getValue(pageId))
        }

        fun resolve(widget: MathWidget): MathWidget? {
            val explicitPageId = widget.notePageId?.takeIf { it > 0L }
            val pageId = if (explicitPageId != null) {
                explicitPageId.takeIf(indexById::containsKey)
            } else {
                widget.notePageIndexForCanvas()?.let(pageIds::getOrNull)
            } ?: return null
            return widget.copy(notePageId = pageId, pageIndex = notePageIndexToStoredMathPageIndex(indexById.getValue(pageId)))
        }
    }

    /**
     * Content whose page is not in the page list: a page list that was cut short or merged wrongly,
     * or a page delete that stopped after publishing the new list. Either way it is kept, in the
     * snapshot formats it was read from (uncompressed): `strokes.bin` is a [NoteSnapshot],
     * `images.bin` an [ImageObjectSnapshot], `math.bin` a [MathSnapshot].
     */
    private fun quarantineOrphans(
        noteId: Long,
        branchId: String,
        orphanStrokes: List<StrokeData>,
        orphanImages: List<ImageObjectData>,
        orphanMath: List<MathWidget>,
    ) {
        if (orphanStrokes.isEmpty() && orphanImages.isEmpty() && orphanMath.isEmpty()) return
        val quarantine = quarantine ?: return
        val entry = quarantine.newEntry(
            noteId,
            "orphans",
            "branch=$branchId strokes=${orphanStrokes.size} images=${orphanImages.size} math=${orphanMath.size}",
        )
        if (orphanStrokes.isNotEmpty()) {
            quarantine.writeBytes(entry, "strokes.bin", proto.encodeToByteArray(NoteSnapshot.serializer(), NoteSnapshot(strokes = orphanStrokes)))
        }
        if (orphanImages.isNotEmpty()) {
            quarantine.writeBytes(entry, "images.bin", proto.encodeToByteArray(ImageObjectSnapshot.serializer(), ImageObjectSnapshot(objects = orphanImages)))
        }
        if (orphanMath.isNotEmpty()) {
            quarantine.writeBytes(
                entry, "math.bin",
                proto.encodeToByteArray(
                    MathSnapshot.serializer(),
                    orphanMath.map(MathWidget::toSnapshot).let { data -> MathSnapshot(version = requiredMathWidgetFileVersion(data), widgets = data) },
                ),
            )
        }
    }

    /** Returns each copied stroke's new ID by its source ID (the page store copies with the same IDs). */
    fun copyPage(
        noteId: Long, branchId: String, sourcePageId: Long, targetPage: PageContentData,
        targetPages: List<PageContentData>, nextStrokeId: () -> Int,
        /** (count, floor): new image IDs, each at least floor, the branch's largest ID plus one. */
        allocateImageIds: (Int, Long) -> List<Long>,
    ): Map<Int, Int> {
        val source = loadAndReconcile(noteId, branchId)
        if (source.pages.none { it.pageId == sourcePageId }) throw IOException("Source page is absent: $sourcePageId")
        val strokeIds = linkedMapOf<Int, Int>()
        val copiedStrokes = source.strokes.filter { it.pageId == sourcePageId }.map {
            it.copy(id = nextStrokeId().also { copy -> strokeIds[it.id] = copy }, pageId = targetPage.pageId, pageIndex = targetPage.pageIndex)
        }
        val sourceImages = source.images.filter { it.pageId == sourcePageId }
        val imageIds = allocateImageIds(sourceImages.size, (source.images.maxOfOrNull { it.id } ?: 0L) + 1L)
        val copiedImages = sourceImages.mapIndexed { index, image ->
            image.copy(id = imageIds[index], pageId = targetPage.pageId, pageIndex = targetPage.pageIndex)
        }
        val copiedMath = source.mathWidgets.filter { it.notePageId == sourcePageId }.map {
            it.copy(id = nextMathWidgetId(), notePageId = targetPage.pageId,
                pageIndex = notePageIndexToStoredMathPageIndex(targetPage.pageIndex))
        }
        try {
            // Write content first; only the final page snapshot makes it visible.
            strokes.writeSnapshot(noteId, branchId, source.strokes + copiedStrokes)
            images.writeImageObjects(noteId, branchId, source.images + copiedImages)
            math.writeWidgets(noteId, branchId, source.mathWidgets + copiedMath)
            pages.savePageContents(noteId, branchId, targetPages)
        } catch (failure: Throwable) {
            runCatching { strokes.writeSnapshot(noteId, branchId, source.strokes) }
            runCatching { images.writeImageObjects(noteId, branchId, source.images) }
            runCatching { math.writeWidgets(noteId, branchId, source.mathWidgets) }
            throw failure
        }
        return strokeIds
    }

    /**
     * Writes [remainingPages], the caller's page list without [pageId], and removes [pageId]'s
     * strokes, images and math. The list is written even when the legacy list lacks [pageId]:
     * the caller's list is the one the page store takes. Returns the list as written.
     */
    fun deletePage(noteId: Long, branchId: String, pageId: Long, remainingPages: List<PageContentData>): List<PageContentData> {
        val source = loadAndReconcile(noteId, branchId)
        // Cleanup may fail after the visibility commit; a later complete load reconciles it.
        val written = pages.savePageContents(noteId, branchId, remainingPages)
        // Without the page, reconciliation already moved any content of it to quarantine.
        if (source.pages.none { it.pageId == pageId }) return written
        strokes.writeSnapshot(noteId, branchId, source.strokes.filterNot { it.pageId == pageId })
        images.writeImageObjects(noteId, branchId, source.images.filterNot { it.pageId == pageId })
        math.writeWidgets(noteId, branchId, source.mathWidgets.filterNot { it.notePageId == pageId })
        return written
    }
}
