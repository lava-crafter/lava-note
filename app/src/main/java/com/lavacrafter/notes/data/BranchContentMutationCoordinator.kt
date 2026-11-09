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
    /** Receives content that reconciliation removes (A5); null only in tests that do not care. */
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
        val indexById = normalizedPages.mapIndexed { index, page -> page.pageId to index }.toMap()
        fun resolvePageId(pageId: Long, pageIndex: Int): Long? {
            // A positive page ID is authoritative.  Falling back to its former visual index
            // would attach orphaned content to whichever page later occupies that index.
            if (pageId > 0L) return pageId.takeIf(indexById::containsKey)
            return normalizedPages.getOrNull(pageIndex)?.pageId
        }
        val normalizedStrokes = rawStrokes.mapNotNull { stroke ->
            val pageId = resolvePageId(stroke.pageId, stroke.pageIndex) ?: return@mapNotNull null
            stroke.copy(pageId = pageId, pageIndex = indexById.getValue(pageId))
        }
        val normalizedImages = rawImages.mapNotNull { image ->
            val pageId = resolvePageId(image.pageId, image.pageIndex) ?: return@mapNotNull null
            image.copy(pageId = pageId, pageIndex = indexById.getValue(pageId))
        }
        val normalizedMath = rawMath.mapNotNull { widget ->
            val explicitPageId = widget.notePageId?.takeIf { it > 0L }
            val pageId = if (explicitPageId != null) {
                explicitPageId.takeIf(indexById::containsKey)
            } else {
                widget.notePageIndexForCanvas()?.let(normalizedPages::getOrNull)?.pageId
            } ?: return@mapNotNull null
            widget.copy(notePageId = pageId, pageIndex = notePageIndexToStoredMathPageIndex(indexById.getValue(pageId)))
        }
        // No reconciliation write happens before all four snapshots were read successfully, and
        // none before the content it removes is safely in quarantine (A5).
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
                proto.encodeToByteArray(MathSnapshot.serializer(), MathSnapshot(widgets = orphanMath.map(MathWidget::toSnapshot))),
            )
        }
    }

    fun copyPage(
        noteId: Long, branchId: String, sourcePageId: Long, targetPage: PageContentData,
        targetPages: List<PageContentData>, nextStrokeId: () -> Int, nextImageId: () -> Long,
    ) {
        val source = loadAndReconcile(noteId, branchId)
        if (source.pages.none { it.pageId == sourcePageId }) throw IOException("Source page is absent: $sourcePageId")
        val copiedStrokes = source.strokes.filter { it.pageId == sourcePageId }.map {
            it.copy(id = nextStrokeId(), pageId = targetPage.pageId, pageIndex = targetPage.pageIndex)
        }
        val copiedImages = source.images.filter { it.pageId == sourcePageId }.map {
            it.copy(id = nextImageId(), pageId = targetPage.pageId, pageIndex = targetPage.pageIndex)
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
    }

    fun deletePage(noteId: Long, branchId: String, pageId: Long, remainingPages: List<PageContentData>) {
        val source = loadAndReconcile(noteId, branchId)
        if (source.pages.none { it.pageId == pageId }) return
        // Cleanup may fail after the visibility commit; a later complete load reconciles it.
        pages.savePageContents(noteId, branchId, remainingPages)
        strokes.writeSnapshot(noteId, branchId, source.strokes.filterNot { it.pageId == pageId })
        images.writeImageObjects(noteId, branchId, source.images.filterNot { it.pageId == pageId })
        math.writeWidgets(noteId, branchId, source.mathWidgets.filterNot { it.notePageId == pageId })
    }
}
