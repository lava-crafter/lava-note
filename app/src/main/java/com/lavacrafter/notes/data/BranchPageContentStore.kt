// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import android.util.Log
import com.lavacrafter.notes.ink.pdf.internal.PdfiumBackend
import com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle
import com.lavacrafter.notes.model.PageLayout
import java.io.File
import java.io.IOException
import java.util.LinkedHashMap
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
    private val snapshots = RecoverableCompressedSnapshotStore(proto)

    fun loadPageContents(noteId: Long, branchId: String): List<PageContentData> {
        val stored = normalizeLegacyCornell(readPageContents(noteId, branchId))
        val defaults = pageMetadataStore.readDefaults(noteId)
        pageMetadataStore.ensureNextPageIdAtLeast(noteId, (stored.maxOfOrNull { it.pageId } ?: 0L) + 1L)
        val normalized = PageLayout.canonicalPageContents(
            pageContents = stored,
            minimumPageCount = 1,
            defaults = defaults,
            allocatePageId = { pageMetadataStore.allocatePageIds(noteId, 1).single() },
        )
        val refreshed = refreshPdfPageDimensionsIfNeeded(noteId, normalized)
        // Loading never repairs a single snapshot in isolation. BranchContentMutationCoordinator
        // persists reconciliation only after pages, strokes, images, and math all read cleanly.
        return refreshed
    }

    /**
     * [loadPageContents] when it writes nothing; null when it would write: the page
     * counter is missing or behind the stored pages, or a page needs a new ID. Unreadable page
     * contents also give null, so the caller's [loadPageContents] reports them.
     */
    fun loadPageContentsWithoutWrite(noteId: Long, branchId: String): List<PageContentData>? {
        val stored = try {
            normalizeLegacyCornell(readPageContents(noteId, branchId))
        } catch (failure: IOException) {
            return null
        }
        val next = pageMetadataStore.peekNextPageId(noteId) ?: return null
        if (next < ((stored.maxOfOrNull { it.pageId } ?: 0L) + 1L).coerceAtLeast(1L)) return null
        val normalized = try {
            PageLayout.canonicalPageContents(
                pageContents = stored,
                minimumPageCount = 1,
                defaults = pageMetadataStore.readDefaults(noteId),
                allocatePageId = { throw PageIdNeeded() },
            )
        } catch (needed: PageIdNeeded) {
            return null
        }
        return refreshPdfPageDimensionsIfNeeded(noteId, normalized)
    }

    private class PageIdNeeded : RuntimeException(null, null, false, false)

    /** Writes [pageContents] in canonical form (see [PageLayout.canonicalPageContents]) and returns what it wrote. */
    fun savePageContents(noteId: Long, branchId: String, pageContents: List<PageContentData>): List<PageContentData> {
        val normalized = canonicalPageContents(noteId, pageContents)
        writeCanonicalPageContents(noteId, branchId, normalized)
        return normalized
    }

    /**
     * The first half of [savePageContents]: [pageContents] in the form it would write. Moves the
     * page ID counter and may allocate IDs, but does not touch the page list.
     */
    fun canonicalPageContents(noteId: Long, pageContents: List<PageContentData>): List<PageContentData> {
        pageMetadataStore.ensureNextPageIdAtLeast(noteId, (pageContents.maxOfOrNull { it.pageId } ?: 0L) + 1L)
        return PageLayout.canonicalPageContents(
            pageContents = normalizeLegacyCornell(pageContents),
            minimumPageCount = 1,
            defaults = pageMetadataStore.readDefaults(noteId),
            allocatePageId = { pageMetadataStore.allocatePageIds(noteId, 1).single() },
        )
    }

    /** The second half of [savePageContents]: writes a list [canonicalPageContents] returned. */
    fun writeCanonicalPageContents(noteId: Long, branchId: String, normalized: List<PageContentData>) {
        writePageContents(noteId, branchId, normalized)
    }

    /** The page list of a new empty branch: one page with the note's defaults. Writes only the page ID counter. */
    fun emptyBranchPages(noteId: Long): List<PageContentData> {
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
        return listOf(page)
    }

    fun readPageContents(noteId: Long, branchId: String): List<PageContentData> {
        val pageContentFile = fileStore.branchPageContentFile(noteId, branchId)
        return when (val result = snapshots.read(pageContentFile, PageContentSnapshot.serializer(), PageContentSnapshot::version, setOf(2))) {
            is SnapshotReadResult.Present -> result.value.entries
            SnapshotReadResult.Missing -> throw IOException("Missing page content noteId=$noteId branchId=$branchId")
            is SnapshotReadResult.UnsupportedVersion -> throw IOException("Unsupported page content version=${result.version} noteId=$noteId branchId=$branchId")
            is SnapshotReadResult.Unreadable -> throw IOException("Unreadable page content noteId=$noteId branchId=$branchId", result.cause)
        }
    }

    /**
     * Reads an existing page snapshot without performing load-time repair.  A branch-content
     * transaction uses this first, so no file is rewritten until every sibling snapshot has
     * proved readable.
     */
    internal fun readPageContentsStrict(noteId: Long, branchId: String): List<PageContentData> {
        val pages = readPageContents(noteId, branchId)
        if (pages.isEmpty() || pages.any { it.pageId <= 0L }) {
            throw IOException("Invalid page content noteId=$noteId branchId=$branchId")
        }
        return pages
    }

    internal fun readPageContentsForAssetScan(noteId: Long, branchId: String): List<PageContentData>? =
        readPageContentsForAssetScan(fileStore.branchPageContentFile(noteId, branchId))

    /** As [readPageContentsForAssetScan], from [pageContentFile] wherever it is (a retired legacy file). */
    internal fun readPageContentsForAssetScan(pageContentFile: File): List<PageContentData>? {
        return when (val result = snapshots.read(pageContentFile, PageContentSnapshot.serializer(), PageContentSnapshot::version, setOf(2))) {
            is SnapshotReadResult.Present -> result.value.entries
            else -> {
                Log.w(TAG, "asset scan skipped unreadable page content file=$pageContentFile result=$result")
                null
            }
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

    private fun normalizeLegacyCornell(pageContents: List<PageContentData>): List<PageContentData> =
        pageContents.map(PageContentData::withLegacyCornellAsBlank)

    internal fun refreshPdfPageDimensionsIfNeeded(
        noteId: Long,
        pageContents: List<PageContentData>,
    ): List<PageContentData> {
        val pdfEntries = pageContents.filter { it.type == PageContentType.PDF && !it.sourcePath.isNullOrBlank() }
        if (pdfEntries.isEmpty() || pdfEntries.all { entry ->
                entry.background.pdfSourceMetricsVersion >= 1 &&
                    entry.background.pdfSourceWidth?.isFinite() == true &&
                    entry.background.pdfSourceHeight?.isFinite() == true &&
                    entry.background.pdfSourceWidth > 0f && entry.background.pdfSourceHeight > 0f
            }) {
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
            if (!width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f) {
                entry
            } else {
                entry.copy(
                    pageSize = entry.pageSize.copy(width = width, height = height),
                    background = entry.background.copy(
                        pdfSourceWidth = width,
                        pdfSourceHeight = height,
                        pdfSourceMetricsVersion = 1,
                    ),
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
        snapshots.write(pageContentFile, PageContentSnapshot.serializer(), snapshot)
    }
}
