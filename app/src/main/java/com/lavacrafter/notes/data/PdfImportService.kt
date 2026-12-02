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
import java.util.UUID
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

internal data class PdfSourcePageSize(val width: Float, val height: Float)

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

/** A PDF copied and inspected outside the note lock (#141 PR7), waiting for [PdfImportService.commitLocked]. */
internal class StagedPdf(
    val noteId: Long,
    val asset: StagedAsset,
    /** The source's name, sanitized; the final name is chosen from it under the lock. */
    val fileName: String,
    val pageSizes: List<PdfSourcePageSize>,
) : Closeable by asset

/**
 * Where an import's pages go, held as the pages on either side of the index the user chose. The
 * PDF stages without the note lock (#141 PR7), so a page edit from another pane on the same note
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
         * [pages] is the stored list as read, while [resolve] gets the canonical one the commit
         * loads. Canonicalisation keeps order and count but gives a page with no ID or a repeated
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
 * Imports a PDF in two steps (#141 PR7): [stage] copies and inspects it without the note lock;
 * [commitLocked] publishes the copy and commits the page list while the caller holds the lock.
 */
internal class PdfImportService(
    context: Context,
    private val fileStore: NoteContentFileStore,
    private val pageMetadataStore: PageMetadataStore,
    private val branchPageContentStore: BranchPageContentStore,
    private val sourceInspector: PdfSourceInspector = PdfiumSourceInspector(context),
) {
    private val applicationContext = context.applicationContext

    /**
     * Copies [sourceUri] into a staging file of [noteId]'s `pdf/` and reads its page sizes. Null when
     * the source cannot be read or is not a PDF with at least one page; the staging file is then
     * gone. Cancellation propagates. Must not be called with the note lock held.
     */
    suspend fun stage(noteId: Long, sourceUri: Uri): StagedPdf? {
        val sourceFileName = runCatching { resolveSourceFileName(sourceUri) }
            .getOrElse { "imported_pdf_${UUID.randomUUID()}" }
        val fileName = (if (sourceFileName.endsWith(".pdf", ignoreCase = true)) sourceFileName else "$sourceFileName.pdf")
            .sanitizeFileName()
            .ifBlank { "imported.pdf" }
        val asset = stageCopy(applicationContext, sourceUri, fileStore.ensurePdfAssetsDir(noteId), TAG) ?: return null
        try {
            coroutineContext.ensureActive()
            // PdfiumBackend.getPageDimensions reads every page size in one native call whatever
            // indices it is given, so there is nothing to split; cancellation is checked around it.
            // Throwable, as before PR7: Pdfium fails with Errors too (UnsatisfiedLinkError, OOM on a
            // huge page count), and those mean "not importable", not a crash.
            val sizes = try {
                sourceInspector.inspect(asset.file)
            } catch (error: Throwable) {
                Log.e(TAG, "cannot inspect pdf noteId=$noteId", error)
                null
            }
            coroutineContext.ensureActive()
            if (sizes.isNullOrEmpty()) {
                asset.close()
                return null
            }
            return StagedPdf(noteId, asset, fileName, sizes)
        } catch (failure: Throwable) {
            asset.close()
            throw failure
        }
    }

    /**
     * Publishes [staged] under a name free in `pdf/` and commits its pages into [branchId]'s page
     * list. The caller holds the note lock. Nothing here suspends, so a commit that started is not
     * cut short by cancellation between the rename and the page list.
     *
     * [insertAtPageIndex]: where the pages go (null: the end); [insertionAnchor], when given, takes
     * its place. [replacePageId]: a page the PDF's pages replace, taking its position (the caller
     * checked it holds nothing; null when it is gone). [sourcePageIndexes]: the source pages to
     * commit, in order (null: all; #142 passes a selection).
     */
    fun commitLocked(
        staged: StagedPdf,
        branchId: String,
        insertAtPageIndex: Int?,
        sourcePageIndexes: List<Int>? = null,
        replacePageId: Long? = null,
        insertionAnchor: PageInsertionAnchor? = null,
    ): PdfImportResult? {
        val noteId = staged.noteId
        val selected = sourcePageIndexes ?: staged.pageSizes.indices.toList()
        require(selected.isNotEmpty() && selected.distinct().size == selected.size && selected.all { it in staged.pageSizes.indices }) {
            "Invalid source page selection $selected of ${staged.pageSizes.size}"
        }
        val pdfAssetsDir = fileStore.ensurePdfAssetsDir(noteId)
        val targetFileName = pdfAssetsDir.uniqueFileName(staged.fileName)
        val target = File(pdfAssetsDir, targetFileName)
        val relativePath = "pdf/$targetFileName"
        return try {
            val loadedPages = branchPageContentStore.loadPageContents(noteId, branchId)
            val replacedIndex = replacePageId?.let { id -> loadedPages.indexOfFirst { it.pageId == id } }
            if (replacedIndex != null && replacedIndex < 0) return null
            val existingPages = if (replacedIndex == null) loadedPages else loadedPages.filterIndexed { index, _ -> index != replacedIndex }
            val insertedPageStart = replacedIndex
                ?: insertionAnchor?.resolve(existingPages)
                ?: (insertAtPageIndex ?: existingPages.size).coerceIn(0, existingPages.size)
            staged.asset.publish(target)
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
            branchPageContentStore.savePageContents(noteId, branchId, updatedPages)
            PdfImportResult(insertedPageStart, selected.size, relativePath)
        } catch (error: Throwable) {
            Log.w(TAG, "import failed noteId=$noteId", error)
            // The page-list write can fail after its own rename; only then is the asset referenced.
            // An Error (OOM building the page list) also gets here, so a published file is not
            // left behind; it is then rethrown.
            if (staged.asset.published != null && !isAssetCommitted(noteId, branchId, relativePath)) target.delete()
            if (error !is Exception) throw error
            null
        }
    }

    /**
     * [stage] and [commitLocked] in one go, without the note lock, the deleted-note check or the
     * page-store mirror. Tests only; production imports go through [NoteContentRepository.importPdf].
     */
    @VisibleForTesting
    suspend fun import(noteId: Long, branchId: String, sourceUri: Uri, insertAtPageIndex: Int?): PdfImportResult? =
        stage(noteId, sourceUri)?.use { staged -> commitLocked(staged, branchId, insertAtPageIndex) }

    private fun isAssetCommitted(noteId: Long, branchId: String, relativePath: String): Boolean =
        branchPageContentStore.readPageContentsForAssetScan(noteId, branchId)
            .orEmpty()
            .any { it.background.assetPath == relativePath }

    private companion object {
        const val TAG = "PdfImportService"
    }
}
