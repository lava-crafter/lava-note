// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.lavacrafter.notes.ink.pdf.internal.PdfiumBackend
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

data class PdfSourcePageSize(val width: Float, val height: Float)

internal fun interface PdfSourceInspector {
    fun inspect(file: File): List<PdfSourcePageSize>?
}

internal class PdfiumSourceInspector(context: Context) : PdfSourceInspector {
    private val backend = PdfiumBackend(context.applicationContext)

    override fun inspect(file: File): List<PdfSourcePageSize>? {
        val handle = backend.openDocument(file) ?: return null
        return try {
            if (handle.pageCount <= 0) return null
            backend.getPageDimensions(handle, (0 until handle.pageCount).toList())?.map { size ->
                val width = size.width.toFloat()
                val height = size.height.toFloat()
                if (!width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f) return null
                PdfSourcePageSize(width, height)
            }
        } finally {
            handle.close()
        }
    }
}

/**
 * A PDF copied to the app's import-preview directory and inspected before any note owns it, so the
 * user can pick its pages. [PdfImportService.adopt] moves the copy into a note's `pdf/`; [close]
 * deletes it unless it was adopted. Only one adopt succeeds.
 */
class PdfImportPreview internal constructor(
    private val asset: StagedAsset,
    val pageSizes: List<PdfSourcePageSize>,
    /** Where the copy came from; only for reporting. */
    val sourceUri: Uri,
    /** The source's display name, when the provider gave one. */
    val displayName: String?,
) : Closeable {
    private val released = AtomicBoolean(false)

    /** The copy to render thumbnails from; gone once adopted or closed. */
    val file: File get() = asset.file

    val pageCount: Int get() = pageSizes.size

    /** Hands the copy over once; null when it was already adopted or closed. */
    internal fun take(): StagedAsset? = if (released.compareAndSet(false, true)) asset else null

    override fun close() {
        take()?.close()
    }
}

/** A PDF copied and inspected outside the note lock, waiting for [PdfImportService.commitLocked]. */
internal class StagedPdf(
    val noteId: Long,
    val asset: StagedAsset,
    val pageSizes: List<PdfSourcePageSize>,
) : Closeable by asset

/**
 * Where an import's pages go, held as the pages on either side of the index the user chose. The
 * PDF stages without the note lock, so a page edit from another pane on the same note
 * can commit first; resolving the neighbours under the lock keeps the pages where the user put
 * them. Falls back to [index] when both neighbours are gone.
 */
internal data class PageInsertionAnchor(val index: Int, val afterPageId: Long?, val beforePageId: Long?) {
    fun resolve(pages: List<PageContentData>): Int {
        afterPageId?.let { id -> pages.indexOfFirst { it.pageId == id }.takeIf { it >= 0 }?.let { return it + 1 } }
        beforePageId?.let { id -> pages.indexOfFirst { it.pageId == id }.takeIf { it >= 0 }?.let { return it } }
        return index.coerceIn(0, pages.size)
    }

    companion object {
        /**
         * [pages] is the list as read before staging, while [resolve] gets the one the commit
         * starts from, canonicalised. Canonicalisation keeps order and count but gives a page with no ID or a repeated
         * ID a new one, and fills an empty list with one page. So [index] is kept as given (the
         * commit coerces it to the list it sees) and only IDs canonicalisation keeps anchor.
         */
        fun at(pages: List<PageContentData>, index: Int): PageInsertionAnchor {
            val at = index.coerceIn(0, pages.size)
            val idCounts = pages.groupingBy { it.pageId }.eachCount()
            fun stableId(page: PageContentData?): Long? = page?.pageId?.takeIf { it > 0L && idCounts[it] == 1 }
            return PageInsertionAnchor(index, stableId(pages.getOrNull(at - 1)), stableId(pages.getOrNull(at)))
        }
    }
}

/**
 * Imports a PDF in two steps: [stage] copies and inspects it without the note lock;
 * [commitLocked] publishes the copy and commits the page list while the caller holds the lock.
 */
/**
 * An import's page-list write failed and may still have landed, so whether the page list holds the
 * imported pages is not known. The import is not reported; the published PDF stays, as the list may
 * name it (the asset GC frees it otherwise).
 */
internal class UncertainPageListWriteException(noteId: Long, branchId: String, cause: Throwable) :
    java.io.IOException("Page-list write of an import may have landed noteId=$noteId branchId=$branchId", cause)

internal class PdfImportService(
    context: Context,
    private val fileStore: NoteContentFileStore,
    private val pageMetadataStore: PageMetadataStore,
    /** For [import], which tests use: the page store its pages are read from and written to. */
    private val branchPageStore: BranchPageStore,
    /**
     * [branchId]'s page list as it stands, to tell whether a failed import's asset is referenced;
     * null when it cannot be read, and the asset is then kept.
     */
    private val readPageList: (noteId: Long, branchId: String) -> List<PageContentData>?,
    private val sourceInspector: PdfSourceInspector = PdfiumSourceInspector(context),
    private val quarantine: NoteQuarantine = NoteQuarantine(fileStore),
) {
    private val applicationContext = context.applicationContext

    /**
     * Copies [sourceUri] into a staging file of [noteId]'s `pdf/` and reads its page sizes. Null when
     * the source cannot be read or is not a PDF with at least one page; the staging file is then
     * gone. Cancellation propagates. Must not be called with the note lock held.
     */
    suspend fun stage(noteId: Long, sourceUri: Uri): StagedPdf? {
        val asset = stageCopy(applicationContext, sourceUri, fileStore.ensurePdfAssetsDir(noteId), TAG) ?: return null
        val sizes = inspectOrClose(asset, "noteId=$noteId") ?: return null
        return StagedPdf(noteId, asset, sizes)
    }

    /**
     * Copies [sourceUri] into the import-preview directory and reads its page sizes, for the page
     * selection screen. Null, leaving nothing behind, when the source cannot be read or is not a PDF
     * with at least one page. Copies a dead process left there are removed first. Cancellation propagates.
     */
    suspend fun stagePreview(sourceUri: Uri, displayName: String?): PdfImportPreview? {
        val directory = fileStore.ensurePdfImportPreviewDir()
        ImportStaging.removeLeftovers(listOf(directory))
        val asset = stageCopy(applicationContext, sourceUri, directory, TAG) ?: return null
        val sizes = inspectOrClose(asset, "preview") ?: return null
        return PdfImportPreview(asset, sizes, sourceUri, displayName)
    }

    /**
     * Moves [preview]'s copy into a staging file of [noteId]'s `pdf/`, as [stage] would have written
     * it, so [commitLocked] treats it the same. Copies when the rename fails. Null when the preview
     * was already adopted or closed, or the copy failed; the preview's file is gone either way.
     * Must not be called with the note lock held.
     */
    suspend fun adopt(preview: PdfImportPreview, noteId: Long): StagedPdf? {
        val asset = preview.take() ?: return null
        try {
            val directory = fileStore.ensurePdfAssetsDir(noteId)
            val target = ImportStaging.newFile(directory)
            val adopted = if (asset.file.renameTo(target)) {
                StagedAsset(target, asset.sha256)
            } else {
                ImportStaging.release(target)
                Log.w(TAG, "cannot move preview into noteId=$noteId; copying")
                stageAsset(directory) { output ->
                    asset.file.inputStream().use { input -> input.copyTo(output, STAGING_COPY_BUFFER) }
                    true
                }?.takeIf { copy ->
                    (copy.sha256 == asset.sha256).also { same -> if (!same) copy.close() }
                }
            } ?: return null
            return StagedPdf(noteId, adopted, preview.pageSizes)
        } finally {
            // Deletes what is left at the preview path (nothing after a rename) and releases it.
            asset.close()
        }
    }

    /** Pdfium page sizes of [asset]'s file; on any failure null, with [asset] closed. */
    private suspend fun inspectOrClose(asset: StagedAsset, label: String): List<PdfSourcePageSize>? {
        try {
            coroutineContext.ensureActive()
            // PdfiumBackend.getPageDimensions reads every page size in one native call whatever
            // indices it is given, so there is nothing to split; cancellation is checked around it.
            // Throwable: Pdfium fails with Errors too (UnsatisfiedLinkError, OOM on a
            // huge page count), and those mean "not importable", not a crash.
            val sizes = try {
                sourceInspector.inspect(asset.file)
            } catch (error: Throwable) {
                Log.e(TAG, "cannot inspect pdf $label", error)
                null
            }
            coroutineContext.ensureActive()
            if (sizes.isNullOrEmpty()) {
                asset.close()
                return null
            }
            return sizes
        } catch (failure: Throwable) {
            asset.close()
            throw failure
        }
    }

    /**
     * Publishes [staged] as `pdf/<sha256>.pdf`, or reuses that file when the note already has it, and
     * commits its pages into [branchId]'s page list. The caller holds the note lock. Nothing here suspends, so a commit that started is not
     * cut short by cancellation between the rename and the page list.
     *
     * [pages]: the branch's current page list, which the caller read. [insertAtPageIndex]: where
     * the pages go (null: the end); [insertionAnchor], when given, takes its place.
     * [replacePageId]: a page the PDF's pages replace, taking its position (the caller checked it
     * holds nothing; a null result when it is gone). [sourcePageIndexes]: the source pages to
     * commit, in order (null: all).
     *
     * [writePageList] writes the new page list; the caller passes the page store's write. A failure
     * before it gives a null result and writes nothing. A failed page-list write may still have
     * landed, so it throws [UncertainPageListWriteException].
     */
    fun commitLocked(
        staged: StagedPdf,
        branchId: String,
        pages: List<PageContentData>,
        insertAtPageIndex: Int?,
        sourcePageIndexes: List<Int>? = null,
        replacePageId: Long? = null,
        insertionAnchor: PageInsertionAnchor? = null,
        writePageList: (List<PageContentData>) -> Unit,
    ): PdfImportResult? {
        val noteId = staged.noteId
        val selected = sourcePageIndexes ?: staged.pageSizes.indices.toList()
        require(selected.isNotEmpty() && selected.distinct().size == selected.size && selected.all { it in staged.pageSizes.indices }) {
            "Invalid source page selection $selected of ${staged.pageSizes.size}"
        }
        val pdfAssetsDir = fileStore.ensurePdfAssetsDir(noteId)
        val targetFileName = staged.asset.assetName("pdf")
        val target = File(pdfAssetsDir, targetFileName)
        val relativePath = "pdf/$targetFileName"
        var writingPageList = false
        return try {
            val replacedIndex = replacePageId?.let { id -> pages.indexOfFirst { it.pageId == id } }
            if (replacedIndex != null && replacedIndex < 0) return null
            val existingPages = if (replacedIndex == null) pages else pages.filterIndexed { index, _ -> index != replacedIndex }
            val insertedPageStart = replacedIndex
                ?: insertionAnchor?.resolve(existingPages)
                ?: (insertAtPageIndex ?: existingPages.size).coerceIn(0, existingPages.size)
            staged.asset.publish(target) { quarantine.keepReplacedAsset(noteId, it) }
            val pageIds = pageMetadataStore.allocatePageIds(noteId, selected.size)
            val now = System.currentTimeMillis()
            val importedPages = selected.mapIndexed { position, sourcePageIndex ->
                val size = staged.pageSizes[sourcePageIndex]
                PageContentData(
                    pageId = pageIds[position],
                    pageIndex = insertedPageStart + position,
                    pageKind = NotePageKind.PDF,
                    pageSize = PageSizeData(width = size.width, height = size.height),
                    background = PageBackgroundData(
                        kind = PageBackgroundKind.PDF_PAGE,
                        assetPath = relativePath,
                        pdfSourcePageIndex = sourcePageIndex,
                        pdfSourceWidth = size.width,
                        pdfSourceHeight = size.height,
                        pdfSourceMetricsVersion = 1,
                    ),
                    createdAt = now,
                    updatedAt = now,
                )
            }
            val updatedPages = (
                existingPages.take(insertedPageStart) +
                    importedPages +
                    existingPages.drop(insertedPageStart)
            ).mapIndexed { index, page -> page.copy(pageIndex = index) }
            val written = pageMetadataStore.canonicalPageContents(noteId, updatedPages)
            // Only from here on can the page list on disk have changed.
            writingPageList = true
            writePageList(written)
            PdfImportResult(insertedPageStart, selected.size, relativePath)
        } catch (error: Throwable) {
            Log.w(TAG, "import failed noteId=$noteId", error)
            // The page-list write can fail after its own rename; only then is the asset referenced.
            // An Error (OOM building the page list) also gets here, so a published file is not
            // left behind; it is then rethrown. A file that was there before stays: other pages use it.
            staged.asset.created?.let { created -> if (!isAssetCommitted(noteId, branchId, relativePath)) created.delete() }
            if (error !is Exception) throw error
            if (writingPageList) throw UncertainPageListWriteException(noteId, branchId, error)
            null
        }
    }

    /**
     * [stage] and [commitLocked] in one go, without the note lock or the deleted-note check. Tests of
     * this service only; production imports go through [NoteContentRepository.importPdf].
     */
    @VisibleForTesting
    suspend fun import(noteId: Long, branchId: String, sourceUri: Uri, insertAtPageIndex: Int?): PdfImportResult? =
        stage(noteId, sourceUri)?.use { staged ->
            try {
                val pages = branchPageStore.readManifest(noteId, branchId).pages.map(PageContentData::withLegacyCornellAsBlank)
                commitLocked(staged, branchId, pages, insertAtPageIndex) { written ->
                    branchPageStore.applyPageList(noteId, branchId, written)
                }
            } catch (_: UncertainPageListWriteException) {
                null
            }
        }

    private fun isAssetCommitted(noteId: Long, branchId: String, relativePath: String): Boolean =
        readPageList(noteId, branchId)?.any { it.background.assetPath == relativePath } ?: true

    private companion object {
        const val TAG = "PdfImportService"
    }
}
