package com.lavacrafter.notes.data

import android.content.Context
import android.net.Uri
import android.util.Log
import com.lavacrafter.notes.ink.pdf.PdfOverviewDiskCache
import com.lavacrafter.notes.ink.pdf.internal.PdfiumBackend
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

internal data class PdfSourcePageSize(val width: Float, val height: Float)

internal fun interface PdfSourceInspector {
    fun inspect(file: File): List<PdfSourcePageSize>?
}

internal fun interface PdfOverviewSourceWarmer {
    fun warm(noteId: Long, sourceFile: File, pageSizes: List<PdfSourcePageSize>)
}

internal class PdfiumSourceInspector(context: Context) : PdfSourceInspector {
    private val backend = PdfiumBackend(context.applicationContext)

    override fun inspect(file: File): List<PdfSourcePageSize>? {
        val handle = backend.openDocument(file) ?: return null
        return try {
            if (handle.pageCount <= 0) return null
            (0 until handle.pageCount).map { pageIndex ->
                val size = backend.getPageDimensions(handle, pageIndex) ?: return null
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

/** Copies a PDF asset, inspects source pages, and commits branch-local page metadata. */
internal class PdfImportService(
    context: Context,
    private val fileStore: NoteContentFileStore,
    private val pageMetadataStore: PageMetadataStore,
    private val branchPageContentStore: BranchPageContentStore,
    private val sourceInspector: PdfSourceInspector = PdfiumSourceInspector(context),
    private val overviewSourceWarmer: PdfOverviewSourceWarmer = PdfOverviewSourceWarmer {
            noteId,
            sourceFile,
            pageSizes,
        ->
        PdfOverviewDiskCache.shared(context.applicationContext).warmSource(
            noteId = noteId,
            sourceFile = sourceFile,
            pageSizes = pageSizes,
            anchorPageIndex = 0,
        )
    },
) {
    private val applicationContext = context.applicationContext

    fun import(
        noteId: Long,
        branchId: String,
        sourceUri: Uri,
        insertAtPageIndex: Int?,
    ): PdfImportResult? {
        val pdfAssetsDir = fileStore.ensurePdfAssetsDir(noteId)
        val sourceFileName = runCatching { resolveSourceFileName(sourceUri) }
            .getOrElse { "imported_pdf_${UUID.randomUUID()}" }
        val safeFileName = if (sourceFileName.endsWith(".pdf", ignoreCase = true)) {
            sourceFileName
        } else {
            "$sourceFileName.pdf"
        }
        val targetFileName = pdfAssetsDir.uniqueFileName(
            safeFileName.sanitizeFileName().ifBlank { "imported.pdf" }
        )
        val targetFile = File(pdfAssetsDir, targetFileName)
        if (!copySource(sourceUri, targetFile, noteId)) return null

        val dimensions = try {
            sourceInspector.inspect(targetFile)
        } catch (error: Throwable) {
            Log.e(TAG, "cannot inspect pdf noteId=$noteId", error)
            null
        }
        if (dimensions.isNullOrEmpty()) {
            targetFile.delete()
            return null
        }

        val relativePath = "pdf/$targetFileName"
        return try {
            val existingPages = branchPageContentStore.loadPageContents(noteId, branchId)
            val insertedPageStart = (insertAtPageIndex ?: existingPages.size).coerceIn(0, existingPages.size)
            val pageIds = pageMetadataStore.allocatePageIds(noteId, dimensions.size)
            val importedPages = dimensions.mapIndexed { sourcePageIndex, size ->
                val now = System.currentTimeMillis()
                PageContentData(
                    pageId = pageIds[sourcePageIndex],
                    pageIndex = insertedPageStart + sourcePageIndex,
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
            if (isAssetCommitted(noteId, branchId, relativePath)) {
                try {
                    overviewSourceWarmer.warm(noteId, targetFile, dimensions)
                } catch (error: Throwable) {
                    Log.w(TAG, "overview warmup could not start noteId=$noteId", error)
                }
            }
            PdfImportResult(insertedPageStart, dimensions.size, relativePath)
        } catch (error: Throwable) {
            Log.w(TAG, "import failed noteId=$noteId", error)
            null
        } finally {
            // The page-list commit is the visibility point for the copied asset.
            if (!isAssetCommitted(noteId, branchId, relativePath)) targetFile.delete()
        }
    }

    private fun isAssetCommitted(noteId: Long, branchId: String, relativePath: String): Boolean =
        branchPageContentStore.readPageContentsForAssetScan(noteId, branchId)
            .orEmpty()
            .any { it.background.assetPath == relativePath }

    private fun copySource(sourceUri: Uri, targetFile: File, noteId: Long): Boolean {
        return try {
            if (!targetFile.createNewFile()) {
                Log.w(TAG, "refused existing immutable target file=${targetFile.absolutePath}")
                false
            } else {
                val copied = applicationContext.contentResolver.openInputStream(sourceUri)?.use { input ->
                    FileOutputStream(targetFile).use { output -> input.copyTo(output) }
                    true
                } ?: false
                if (!copied) {
                    Log.w(TAG, "cannot open input stream uri=$sourceUri")
                    targetFile.delete()
                }
                copied
            }
        } catch (error: Throwable) {
            Log.e(TAG, "failed during file copy noteId=$noteId", error)
            targetFile.delete()
            false
        }
    }

    private companion object {
        const val TAG = "PdfImportService"
    }
}
