package com.lavacrafter.notes.data

import android.content.Context
import android.net.Uri
import android.util.Log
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
            val sizes = try {
                sourceInspector.inspect(asset.file)
            } catch (error: Exception) {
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
     * [insertAtPageIndex]: where the pages go (null: the end). [replacePageId]: a page the PDF's
     * pages replace, taking its position (the caller checked it holds nothing; null when it is
     * gone). [sourcePageIndexes]: the source pages to commit, in order (null: all; #142 passes a
     * selection).
     */
    fun commitLocked(
        staged: StagedPdf,
        branchId: String,
        insertAtPageIndex: Int?,
        sourcePageIndexes: List<Int>? = null,
        replacePageId: Long? = null,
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
            val insertedPageStart = replacedIndex ?: (insertAtPageIndex ?: existingPages.size).coerceIn(0, existingPages.size)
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
        } catch (error: Exception) {
            Log.w(TAG, "import failed noteId=$noteId", error)
            // The page-list write can fail after its own rename; only then is the asset referenced.
            if (staged.asset.published != null && !isAssetCommitted(noteId, branchId, relativePath)) target.delete()
            null
        }
    }

    /** [stage] and [commitLocked] in one go, for callers that serialize writers themselves (tests). */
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
