// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import com.lavacrafter.notes.math.MathWidget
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

    /** The legacy strokes, images and math of a branch, as its files hold them. */
    internal class LegacyContent(val strokes: List<StrokeData>, val images: List<ImageObjectData>, val math: List<MathWidget>) {
        /**
         * This content placed by [pageList], the list before a change that moves pages: what names
         * its page only by index gets that page's ID, so it stays on its page as indexes change.
         * Content on no page stays as it is, for the next reconciliation.
         */
        fun placedBy(pageList: List<PageContentData>): LegacyContent {
            val resolver = PageResolver(pageList)
            return LegacyContent(
                strokes.map { resolver.resolve(it) ?: it },
                images.map { resolver.resolve(it) ?: it },
                math.map { resolver.resolve(it) ?: it },
            )
        }

        /**
         * Splits this content, already [placedBy] a page list, into what stays and what names its
         * page only by index yet is on no page of that list: a longer list would put the latter on
         * a page it was never on.
         */
        fun splitIndexOnlyStrays(): Pair<LegacyContent, LegacyContent> {
            val (strayStrokes, keptStrokes) = strokes.partition { it.pageId <= 0L }
            val (strayImages, keptImages) = images.partition { it.pageId <= 0L }
            val (strayMath, keptMath) = math.partition { widget ->
                widget.notePageId?.takeIf { it > 0L } == null && widget.notePageIndexForCanvas() != null
            }
            return LegacyContent(keptStrokes, keptImages, keptMath) to LegacyContent(strayStrokes, strayImages, strayMath)
        }
    }

    /** [branchId]'s legacy strokes (snapshot and log), images and math, unresolved. */
    fun readLegacyContent(noteId: Long, branchId: String): LegacyContent = LegacyContent(
        strokes = strokes.readMergedStrokeData(noteId, branchId).values.toList(),
        images = images.readImageObjects(noteId, branchId),
        math = math.readWidgets(noteId, branchId),
    )

    /** [branchId]'s legacy strokes by page of [pageList]; for a branch without a page store. */
    fun readLegacyStrokesByPage(noteId: Long, branchId: String, pageList: List<PageContentData>): Map<Long, List<StrokeData>> {
        val resolver = PageResolver(pageList)
        return strokes.readMergedStrokeData(noteId, branchId).values.mapNotNull(resolver::resolve).groupBy(StrokeData::pageId)
    }

    /**
     * Adds a copied page to [branchId]'s legacy files: [current], as [readLegacyContent] read
     * them and placed by [pageList], the list the copy was made from, with [copy]'s content added,
     * then [copy]'s page list, which makes it visible. Content on no page stays for the next
     * reconciliation, except what names its page only by index: the longer list would put it on
     * the last page, so it goes to quarantine first. A write that fails puts the content back as
     * far as it can. Returns the page list as written.
     */
    fun writeCopiedPage(
        noteId: Long,
        branchId: String,
        pageList: List<PageContentData>,
        current: LegacyContent,
        copy: PageCopy,
    ): List<PageContentData> {
        val (placed, strays) = current.placedBy(pageList).splitIndexOnlyStrays()
        quarantineOrphans(noteId, branchId, strays.strokes, strays.images, strays.math)
        try {
            // Write content first; only the final page snapshot makes it visible.
            strokes.writeSnapshot(noteId, branchId, placed.strokes + copy.strokes)
            images.writeImageObjects(noteId, branchId, placed.images + copy.images)
            math.writeWidgets(noteId, branchId, placed.math + copy.math)
            return pages.savePageContents(noteId, branchId, copy.result.pageContents)
        } catch (failure: Throwable) {
            runCatching { strokes.writeSnapshot(noteId, branchId, current.strokes) }
            runCatching { images.writeImageObjects(noteId, branchId, current.images) }
            runCatching { math.writeWidgets(noteId, branchId, current.math) }
            throw failure
        }
    }

    /**
     * Writes [remainingPages], [pageList] without [pageId], and removes from [branchId]'s legacy
     * files the strokes, images and math that [pageList] places on [pageId]. Everything else stays,
     * placed by [pageList] (see [LegacyContent.placedBy]); content on no page waits for the next
     * reconciliation. The files are read first, so one that cannot be read fails the delete before
     * anything is written. The list is the visibility commit: cleanup that fails after it leaves
     * content on no page, which the next reconciliation moves to quarantine. Returns the list as
     * written.
     */
    fun deletePage(
        noteId: Long,
        branchId: String,
        pageList: List<PageContentData>,
        pageId: Long,
        remainingPages: List<PageContentData>,
    ): List<PageContentData> {
        val current = readLegacyContent(noteId, branchId)
        val placed = current.placedBy(pageList)
        val written = pages.savePageContents(noteId, branchId, remainingPages)
        val keptStrokes = placed.strokes.filterNot { it.pageId == pageId }
        if (keptStrokes != current.strokes) strokes.writeSnapshot(noteId, branchId, keptStrokes)
        val keptImages = placed.images.filterNot { it.pageId == pageId }
        if (keptImages != current.images) images.writeImageObjects(noteId, branchId, keptImages)
        val keptMath = placed.math.filterNot { it.notePageId == pageId }
        if (keptMath != current.math) math.writeWidgets(noteId, branchId, keptMath)
        return written
    }
}
