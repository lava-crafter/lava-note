package com.lavacrafter.notes.data

import android.content.Context
import android.util.Log
import com.lavacrafter.notes.ink.pdf.internal.PdfiumBackend
import com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle
import com.lavacrafter.notes.model.PageLayout
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.LinkedHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf

@OptIn(ExperimentalSerializationApi::class)
class BranchPageContentStore(
    private val context: Context,
    private val fileStore: NoteContentFileStore,
    private val pageMetadataStore: PageMetadataStore,
    private val proto: ProtoBuf,
) {
    private companion object {
        const val TAG = "BranchPageContentStore"
    }

    fun loadPageContents(noteId: Long, branchId: String): List<PageContentData> {
        val stored = readPageContents(noteId, branchId)
        val defaults = pageMetadataStore.readDefaults(noteId)
        pageMetadataStore.ensureNextPageIdAtLeast(noteId, (stored.maxOfOrNull { it.pageId } ?: 0L) + 1L)
        val normalized = PageLayout.canonicalPageContents(
            pageContents = stored,
            minimumPageCount = 1,
            defaults = defaults,
            allocatePageId = { pageMetadataStore.allocatePageIds(noteId, 1).single() },
        )
        val refreshed = refreshPdfPageDimensionsIfNeeded(noteId, normalized)
        if (refreshed != stored) {
            writePageContents(noteId, branchId, refreshed)
        }
        return refreshed
    }

    fun savePageContents(noteId: Long, branchId: String, pageContents: List<PageContentData>) {
        pageMetadataStore.ensureNextPageIdAtLeast(noteId, (pageContents.maxOfOrNull { it.pageId } ?: 0L) + 1L)
        val normalized = PageLayout.canonicalPageContents(
            pageContents = pageContents,
            minimumPageCount = 1,
            defaults = pageMetadataStore.readDefaults(noteId),
            allocatePageId = { pageMetadataStore.allocatePageIds(noteId, 1).single() },
        )
        writePageContents(noteId, branchId, normalized)
    }

    fun initializeEmptyBranch(noteId: Long, branchId: String): List<PageContentData> {
        val defaults = pageMetadataStore.readDefaults(noteId)
        val now = System.currentTimeMillis()
        val page = PageContentData(
            pageId = pageMetadataStore.allocatePageIds(noteId, 1).single(),
            pageIndex = 0,
            pageKind = NotePageKind.STANDARD,
            pageSize = defaults.defaultPageSize.copy(),
            background = defaults.defaultBackground.copy(params = defaults.defaultBackground.params.toMap()),
            createdAt = now,
            updatedAt = now,
        )
        writePageContents(noteId, branchId, listOf(page))
        return listOf(page)
    }

    fun readPageContents(noteId: Long, branchId: String): List<PageContentData> {
        val pageContentFile = fileStore.branchPageContentFile(noteId, branchId)
        if (!pageContentFile.exists()) return emptyList()
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(pageContentFile))).use { input ->
                val snapshot = proto.decodeFromByteArray(PageContentSnapshot.serializer(), input.readBytes())
                if (snapshot.version == 2) snapshot.entries else emptyList()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "readPageContents failed noteId=$noteId branchId=$branchId", t)
            emptyList()
        }
    }

    internal fun readPageContentsForAssetScan(noteId: Long, branchId: String): List<PageContentData>? {
        val pageContentFile = fileStore.branchPageContentFile(noteId, branchId)
        if (!pageContentFile.exists()) {
            Log.w(TAG, "asset scan skipped missing page content noteId=$noteId branchId=$branchId")
            return null
        }
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(pageContentFile))).use { input ->
                val snapshot = proto.decodeFromByteArray(PageContentSnapshot.serializer(), input.readBytes())
                if (snapshot.version != 2) {
                    Log.w(TAG, "asset scan skipped unsupported page content version=${snapshot.version} noteId=$noteId branchId=$branchId")
                    null
                } else {
                    snapshot.entries
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "asset scan failed reading page content noteId=$noteId branchId=$branchId", t)
            null
        }
    }

    private fun writePageContents(noteId: Long, branchId: String, pageContents: List<PageContentData>) {
        fileStore.ensureBranchDir(noteId, branchId)
        writePageContentSnapshotAtomically(
            pageContentFile = fileStore.branchPageContentFile(noteId, branchId),
            snapshot = PageContentSnapshot(entries = pageContents),
        )
        Log.d(TAG, "savePageContents noteId=$noteId branchId=$branchId entries=${pageContents.size}")
    }

    private fun refreshPdfPageDimensionsIfNeeded(
        noteId: Long,
        pageContents: List<PageContentData>,
    ): List<PageContentData> {
        val pdfEntries = pageContents.filter { it.type == PageContentType.PDF && !it.sourcePath.isNullOrBlank() }
        if (pdfEntries.isEmpty() || pdfEntries.all { it.pageSize.width > 0f && it.pageSize.height > 0f }) {
            return pageContents
        }

        val backend = PdfiumBackend(context)
        val handlesByPath = LinkedHashMap<String, PdfiumDocumentHandle>()
        val refreshed = pageContents.map { entry ->
            val sourcePath = entry.sourcePath
            if (entry.type != PageContentType.PDF || sourcePath.isNullOrBlank()) return@map entry
            val sourceFile = resolvePdfSourceFile(noteId, sourcePath) ?: return@map entry
            val handle = handlesByPath.getOrPut(sourceFile.absolutePath) {
                backend.openDocument(sourceFile) ?: return@map entry
            }
            val dimensions = backend.getPageDimensions(handle, entry.sourcePageIndex) ?: return@map entry
            val width = dimensions.width.toFloat()
            val height = dimensions.height.toFloat()
            if (width <= 0f || height <= 0f ||
                (kotlin.math.abs(entry.pageSize.width - width) < 0.5f &&
                    kotlin.math.abs(entry.pageSize.height - height) < 0.5f)
            ) {
                entry
            } else {
                entry.copy(
                    pageSize = entry.pageSize.copy(width = width, height = height),
                    background = entry.background.copy(pdfSourceWidth = width, pdfSourceHeight = height),
                    updatedAt = System.currentTimeMillis(),
                )
            }
        }
        handlesByPath.values.forEach { handle -> runCatching { handle.close() } }
        return refreshed
    }

    private fun resolvePdfSourceFile(noteId: Long, sourcePath: String): File? {
        val normalizedPath = sourcePath.removePrefix("./")
        File(fileStore.noteDir(noteId), normalizedPath).takeIf { it.exists() }?.let { return it }
        val pdfAsset = File(fileStore.pdfAssetsDir(noteId), normalizedPath.removePrefix("pdf/"))
        return pdfAsset.takeIf { it.exists() }
    }

    private fun writePageContentSnapshotAtomically(pageContentFile: File, snapshot: PageContentSnapshot) {
        val parentFile = pageContentFile.parentFile ?: throw IOException("page content file missing parent directory")
        parentFile.mkdirs()
        val tempFile = File(parentFile, "page_content.bin.tmp")
        val backupFile = File(parentFile, "page_content.bin.bak")
        backupFile.delete()
        GZIPOutputStream(BufferedOutputStream(FileOutputStream(tempFile))).use { output ->
            output.write(proto.encodeToByteArray(PageContentSnapshot.serializer(), snapshot))
        }
        var installed = false
        try {
            if (pageContentFile.exists() && !pageContentFile.renameTo(backupFile)) {
                throw IOException("Unable to back up page content snapshot")
            }
            if (!tempFile.renameTo(pageContentFile)) {
                throw IOException("Unable to replace page content snapshot")
            }
            installed = true
        } finally {
            if (!installed && backupFile.exists()) {
                pageContentFile.delete()
                backupFile.renameTo(pageContentFile)
            }
            tempFile.delete()
            if (installed) backupFile.delete()
        }
    }
}
