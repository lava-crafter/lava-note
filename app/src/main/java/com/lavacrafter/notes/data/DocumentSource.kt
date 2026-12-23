// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.net.Uri
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.matchesCanvasNotePage

data class DocumentPageSnapshot(
    val pageIndex: Int,
    val pageId: Long = 0L,
    val pageContent: PageContentData? = null,
    val strokes: List<Stroke> = emptyList(),
    val mathWidgets: List<MathWidget> = emptyList(),
    val imageObjects: List<ImageObjectData> = emptyList(),
)

/**
 * Tells whether a page's stored content may have changed. While [writeGeneration] is the note's, nothing
 * was written to the note and no stroke is new on its way there; after that, an equal [stamp] still means
 * that this page has not changed.
 */
data class StoredPageVersion(val writeGeneration: Long, val stamp: String)

/** A page as stored, with the strokes on their way to disk. */
class StoredPage(val content: DocumentPageSnapshot, val version: StoredPageVersion)

interface NoteDocumentReader {
    suspend fun loadNote(noteId: Long): NoteLoadResult

    suspend fun loadNote(noteId: Long, branchId: String): NoteLoadResult = loadNote(noteId)

    suspend fun loadPage(noteId: Long, pageIndex: Int): DocumentPageSnapshot

    suspend fun loadPage(noteId: Long, branchId: String, pageIndex: Int): DocumentPageSnapshot =
        loadPage(noteId, pageIndex)

    suspend fun loadPages(noteId: Long, pageIndices: IntRange): List<DocumentPageSnapshot> =
        pageIndices.map { pageIndex -> loadPage(noteId, pageIndex) }

    suspend fun loadPages(noteId: Long, branchId: String, pageIndices: IntRange): List<DocumentPageSnapshot> =
        pageIndices.map { pageIndex -> loadPage(noteId, branchId, pageIndex) }

    /**
     * One page for a picture of it, next to an open canvas: it writes nothing, so that sessions keep the
     * manifest they read, and leaves the session's pages alone. Null when this reader cannot.
     */
    suspend fun readStoredPage(noteId: Long, branchId: String, pageId: Long): StoredPage? = null

    /** The version [readStoredPage] would return now, without reading the page. */
    suspend fun storedPageVersion(noteId: Long, branchId: String, pageId: Long): StoredPageVersion? = null

    /** The note's present [StoredPageVersion.writeGeneration]; cheap enough for the main thread. */
    fun storedWriteGeneration(noteId: Long): Long? = null

    /**
     * Opens the page-demand path used by Canvas. Legacy implementations may return null and keep
     * using the aggregate adapter; the production repository always returns a shared-capable
     * page-backed session.
     */
    fun openDocumentSession(noteId: Long, branchId: String): DocumentSession? = null

    /**
     * For a branch whose load failed with [PageStoreNeedsDegradedRecovery], once the user allowed
     * it: rebuilds its page list from the page directories, in ID order and with default page
     * settings, keeping each page's content. The damaged files are kept in quarantine.
     */
    suspend fun recoverPageListWithDefaults(noteId: Long, branchId: String): Unit =
        throw UnsupportedOperationException("No page store to recover")
}

interface StrokeMutationStore {
    suspend fun appendAdd(noteId: Long, stroke: Stroke)

    suspend fun appendMutations(noteId: Long, mutations: List<BranchNoteMutation>) {
        mutations.forEach { mutation ->
            when (mutation.type) {
                OpType.ADD -> mutation.stroke?.let { stroke -> appendAdd(noteId, mutation.branchId, stroke) }
                OpType.REMOVE_MANY -> appendRemoveMany(noteId, mutation.branchId, mutation.targetIds)
                OpType.CLEAR -> appendClear(noteId, mutation.branchId)
            }
        }
    }

    /**
     * Saves strokes the user has made. Unlike [appendMutations], a store that can keeps them after a failed
     * write and tries again by itself: the exception says they are not saved yet, and the caller must
     * not pass them again.
     */
    suspend fun saveStrokes(noteId: Long, mutations: List<BranchNoteMutation>) = appendMutations(noteId, mutations)

    /** [saveStrokes] for a caller that is being torn down and cannot wait. */
    fun saveStrokesLater(noteId: Long, mutations: List<BranchNoteMutation>) = Unit

    /** True while strokes passed to [saveStrokes] are not on disk. */
    fun hasUnsavedStrokes(noteId: Long): Boolean = false

    /**
     * Tries now to write what [saveStrokes] could not, for one branch or, without [branchId], for the whole
     * note; throws when some of that still is not saved.
     */
    suspend fun retryUnsavedStrokes(noteId: Long, branchId: String? = null) = Unit

    suspend fun appendAdd(noteId: Long, branchId: String, stroke: Stroke) = appendAdd(noteId, stroke)

    suspend fun appendRemoveMany(noteId: Long, targetIds: List<Int>)

    suspend fun appendRemoveMany(noteId: Long, branchId: String, targetIds: List<Int>) =
        appendRemoveMany(noteId, targetIds)

    suspend fun appendClear(noteId: Long)

    suspend fun appendClear(noteId: Long, branchId: String) = appendClear(noteId)

    suspend fun compact(noteId: Long, strokes: List<Stroke>): NotePreviewGenerationResult

    suspend fun compact(noteId: Long, branchId: String, strokes: List<Stroke>): NotePreviewGenerationResult =
        compact(noteId, strokes)
}

interface NotePreviewOperations {
    suspend fun refreshPreview(noteId: Long): NotePreviewGenerationResult =
        NotePreviewGenerationResult.Failed(UnsupportedOperationException("Preview refresh is not supported"))

    suspend fun refreshPreview(noteId: Long, branchId: String): NotePreviewGenerationResult =
        NotePreviewGenerationResult.Failed(UnsupportedOperationException("Preview refresh is not supported"))

    /**
     * [onCommitted] receives a Generated or Empty result as soon as it is on disk, before the call returns.
     * A caller cancelled between the write and the return still learns of it and can publish it; the
     * stale marker is already cleared by then, so nothing else would repair the library thumbnail.
     */
    suspend fun refreshPreview(
        noteId: Long,
        branchId: String,
        onCommitted: (NotePreviewGenerationResult) -> Unit,
    ): NotePreviewGenerationResult = refreshPreview(noteId, branchId).also { result ->
        if (result !is NotePreviewGenerationResult.Failed) onCommitted(result)
    }

    /** True when saved content may be newer than the published preview. */
    suspend fun isPreviewStale(noteId: Long): Boolean = false
}

/** Named Operations to avoid colliding with the concrete [NotePageService]. */
interface NotePageOperations {
    suspend fun loadPageContents(noteId: Long): List<PageContentData> = emptyList()

    suspend fun loadPageContents(noteId: Long, branchId: String): List<PageContentData> =
        loadPageContents(noteId)

    suspend fun savePageContents(noteId: Long, pageContents: List<PageContentData>) = Unit

    suspend fun savePageContents(noteId: Long, branchId: String, pageContents: List<PageContentData>) {
        savePageContents(noteId, pageContents)
    }

    suspend fun addStandardPage(noteId: Long, insertAtPageIndex: Int? = null): PageOperationResult? = null

    suspend fun addStandardPage(noteId: Long, branchId: String, insertAtPageIndex: Int? = null): PageOperationResult? =
        addStandardPage(noteId, insertAtPageIndex)

    suspend fun movePage(noteId: Long, pageId: Long, targetPageIndex: Int): PageOperationResult? = null

    suspend fun movePage(noteId: Long, branchId: String, pageId: Long, targetPageIndex: Int): PageOperationResult? =
        movePage(noteId, pageId, targetPageIndex)

    suspend fun deletePage(noteId: Long, pageId: Long): PageOperationResult? = null

    suspend fun deletePage(noteId: Long, branchId: String, pageId: Long): PageOperationResult? =
        deletePage(noteId, pageId)

    suspend fun copyPage(noteId: Long, pageId: Long, insertAtPageIndex: Int? = null): PageOperationResult? = null

    suspend fun copyPage(noteId: Long, branchId: String, pageId: Long, insertAtPageIndex: Int? = null): PageOperationResult? =
        copyPage(noteId, pageId, insertAtPageIndex)

    suspend fun loadPageDefaults(noteId: Long): NotePageDefaults = NotePageDefaults()

    suspend fun updatePageDefaults(noteId: Long, defaults: NotePageDefaults) = Unit
}

interface NoteBranchGateway : NoteDocumentReader, StrokeMutationStore {
    suspend fun loadNoteBranches(noteId: Long): List<NoteBranchMeta> = listOf(defaultNoteBranch())

    suspend fun loadNoteBranchContent(noteId: Long, branchId: String): NoteBranchContent {
        val result = loadNote(noteId)
        return NoteBranchContent(
            branchId = result.activeNoteBranchId,
            pageContents = result.pageContents,
            strokes = result.strokes,
            mathWidgets = result.mathWidgets,
            imageObjects = result.imageObjects,
            pendingOperationCount = result.pendingOperationCount,
        )
    }

    suspend fun createNoteBranch(noteId: Long, displayName: String): NoteBranchMeta =
        defaultNoteBranch().copy(displayName = displayName)

    suspend fun createEmptyNoteBranch(noteId: Long, displayName: String): NoteBranchMeta {
        val created = createNoteBranch(noteId, displayName)
        appendClear(noteId, created.branchId)
        return created
    }

    suspend fun renameNoteBranch(noteId: Long, branchId: String, displayName: String): List<NoteBranchMeta> =
        loadNoteBranches(noteId)

    suspend fun duplicateNoteBranch(noteId: Long, sourceBranchId: String, displayName: String): NoteBranchMeta =
        createNoteBranch(noteId, displayName)

    suspend fun deleteNoteBranch(noteId: Long, branchId: String): List<NoteBranchMeta> = loadNoteBranches(noteId)

    suspend fun setActiveNoteBranch(noteId: Long, branchId: String): List<NoteBranchMeta> = loadNoteBranches(noteId)
}

interface MathWorkspaceStore : NoteDocumentReader {
    suspend fun saveMathWidgets(noteId: Long, widgets: List<MathWidget>): NotePreviewGenerationResult {
        var previewResult: NotePreviewGenerationResult = NotePreviewGenerationResult.Empty
        widgets.groupBy(MathWidget::pageIndex).forEach { (pageIndex, pageWidgets) ->
            previewResult = saveMathWidgets(noteId, pageIndex, pageWidgets)
        }
        return previewResult
    }

    suspend fun saveMathWidgets(noteId: Long, branchId: String, widgets: List<MathWidget>): NotePreviewGenerationResult =
        saveMathWidgets(noteId, widgets)

    /** Updates only the pages present in a page-backed Canvas; other pages remain untouched. */
    suspend fun saveMathWidgetsForPages(
        noteId: Long,
        branchId: String,
        pageIds: Set<Long>,
        widgets: List<MathWidget>,
    ): NotePreviewGenerationResult {
        if (pageIds.isEmpty()) return NotePreviewGenerationResult.Empty
        val pagesById = loadNote(noteId, branchId).pageContents.associateBy(PageContentData::pageId)
        require(pageIds.all(pagesById::containsKey)) { "Cannot save math widgets for unknown pages" }
        var result: NotePreviewGenerationResult = NotePreviewGenerationResult.Empty
        pageIds.forEach { pageId ->
            val page = pagesById.getValue(pageId)
            result = saveMathWidgets(noteId, branchId, page.pageIndex, widgets.filter {
                it.matchesCanvasNotePage(pageId, page.pageIndex)
            })
        }
        return result
    }

    suspend fun saveMathWidgets(noteId: Long, pageIndex: Int, widgets: List<MathWidget>): NotePreviewGenerationResult

    suspend fun saveMathWidgets(noteId: Long, branchId: String, pageIndex: Int, widgets: List<MathWidget>): NotePreviewGenerationResult =
        saveMathWidgets(noteId, pageIndex, widgets)

    suspend fun loadMathWidgets(noteId: Long): List<MathWidget> = loadNote(noteId).mathWidgets

    suspend fun loadMathWidgets(noteId: Long, branchId: String): List<MathWidget> =
        loadNote(noteId, branchId).mathWidgets

    suspend fun loadMathWorkspaces(noteId: Long): List<MathWorkspaceData> = emptyList()

    suspend fun loadMathWorkspacePages(noteId: Long, workspaceId: Long): List<MathWorkspacePageData> = emptyList()

    suspend fun ensureDefaultMathWorkspacePage(noteId: Long): MathWorkspacePageData? = null

    /** Saves a math page's coordinate system (null restores the default). */
    suspend fun saveMathPageCoordinates(noteId: Long, workspaceId: Long, workspacePageId: Long,
        coordinates: com.lavacrafter.notes.math.MathCoordinateSettings?): MathWorkspacePageData? = null

    suspend fun createMathWorkspace(noteId: Long, name: String): MathWorkspaceData? = null

    suspend fun createMathWorkspacePage(noteId: Long, workspaceId: Long, name: String? = null): MathWorkspacePageData? = null

    suspend fun loadMathWorkspaceWidgets(noteId: Long, workspaceId: Long, workspacePageId: Long): List<MathWidget> = emptyList()

    suspend fun saveMathWorkspaceWidgets(
        noteId: Long,
        workspaceId: Long,
        workspacePageId: Long,
        widgets: List<MathWidget>,
    ): NotePreviewGenerationResult = NotePreviewGenerationResult.Empty

    /** Persists workspace content without forcing synchronous preview generation. */
    suspend fun saveMathWorkspaceContent(
        noteId: Long,
        workspaceId: Long,
        workspacePageId: Long,
        widgets: List<MathWidget>,
    ) {
        saveMathWorkspaceWidgets(noteId, workspaceId, workspacePageId, widgets)
    }

    suspend fun deleteMathWorkspace(
        noteId: Long,
        workspaceId: Long,
        confirmReferencedEmbeds: Boolean = false,
    ): MathWorkspaceDeleteResult = MathWorkspaceDeleteResult(false)

    suspend fun deleteMathWorkspacePage(
        noteId: Long,
        workspaceId: Long,
        workspacePageId: Long,
        confirmReferencedEmbeds: Boolean = false,
    ): MathWorkspaceDeleteResult = MathWorkspaceDeleteResult(false)
}

interface AssetImportService {
    suspend fun importPdf(noteId: Long, sourceUri: Uri, insertAtPageIndex: Int? = null): PdfImportResult? = null

    suspend fun importPdf(noteId: Long, branchId: String, sourceUri: Uri, insertAtPageIndex: Int? = null): PdfImportResult? =
        importPdf(noteId, sourceUri, insertAtPageIndex)

    /**
     * Imports a PDF in place of [replacePageId] in one commit: the PDF's pages take
     * that page's position and the page goes. Null, changing nothing, when the page is gone, is
     * not a standard page, references an asset, or holds strokes, images or math.
     */
    suspend fun importPdfReplacingPage(noteId: Long, branchId: String, sourceUri: Uri, replacePageId: Long): PdfImportResult? = null

    /**
     * Copies [sourceUri] for the import page-selection screen and reads its page sizes. Null when it
     * is not a readable PDF with at least one page. The caller owns the preview and closes it.
     */
    suspend fun stagePdfImportPreview(sourceUri: Uri): PdfImportPreview? = null

    /**
     * [importPdf] for the [sourcePageIndexes] of [preview] (non-empty, distinct, in range), in that
     * order. The whole PDF is stored; only the selected pages enter the page list. The preview's copy
     * is moved into the note, so the preview is used up whatever the result.
     */
    suspend fun importPdfPages(
        noteId: Long,
        branchId: String,
        preview: PdfImportPreview,
        insertAtPageIndex: Int?,
        sourcePageIndexes: List<Int>,
    ): PdfImportResult? = null

    /** [importPdfReplacingPage] for the [sourcePageIndexes] of [preview], as [importPdfPages]. */
    suspend fun importPdfPagesReplacingPage(
        noteId: Long,
        branchId: String,
        preview: PdfImportPreview,
        replacePageId: Long,
        sourcePageIndexes: List<Int>,
    ): PdfImportResult? = null

    suspend fun importImage(
        noteId: Long,
        branchId: String,
        sourceUri: Uri,
        pageIndex: Int,
        pageWidthPx: Float,
        pageHeightPx: Float,
        pageId: Long? = null,
        centerXOnPage: Float? = null,
        centerYOnPage: Float? = null,
        assetPolicy: ImageImportAssetPolicy = ImageImportAssetPolicy.PRESERVE_SOURCE,
        placement: ImageObjectData? = null,
    ): ImageImportResult? = null

    suspend fun saveImageObjects(noteId: Long, branchId: String, imageObjects: List<ImageObjectData>) = Unit

    /** Replaces image state only for the supplied materialized pages. */
    suspend fun saveImageObjectsForPages(
        noteId: Long,
        branchId: String,
        pageIds: Set<Long>,
        imageObjects: List<ImageObjectData>,
    ) = saveImageObjects(noteId, branchId, imageObjects)
}

enum class ImageImportAssetPolicy {
    PRESERVE_SOURCE,
    CLIPBOARD_LOSSLESS_WEBP,
}

interface NoteFileOperations {
    fun deleteNoteFiles(noteId: Long)

    /**
     * The note's next image object ID, at least past every stored image; a canvas starts
     * its own IDs there. Zero when the source keeps no counter.
     */
    suspend fun imageObjectIdFloor(noteId: Long): Long = 0L

    /**
     * Deletes the assets nothing references any more, if a change since the last run may have
     * freed one and no document session of the note is open. Callers run it when a note
     * unloads, after its undo history is gone.
     */
    suspend fun collectPendingAssetGarbage(noteId: Long) = Unit

    fun noteContentFileStore(): NoteContentFileStore? = null
}

/** Backwards-compatible aggregate source for existing callers. */
interface DocumentSource :
    NoteDocumentReader,
    StrokeMutationStore,
    NotePageOperations,
    NoteBranchGateway,
    MathWorkspaceStore,
    NotePreviewOperations,
    AssetImportService,
    NoteFileOperations
