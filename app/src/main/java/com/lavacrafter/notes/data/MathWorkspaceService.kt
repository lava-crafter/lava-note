package com.lavacrafter.notes.data

import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.isRenderableOnMainNote
import com.lavacrafter.notes.math.notePageIndexForCanvas
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import com.lavacrafter.notes.math.resolveMathEmbedWidgets

/** Persists math workspace and embed data; preview policy stays in the repository facade. */
internal class MathWorkspaceService(
    private val branchStore: NoteBranchStore,
    private val strokeBranchStore: StrokeBranchStore,
    private val sharedContentStore: SharedNoteContentStore,
    private val branchPageContentStore: BranchPageContentStore,
    private val branchMathEmbedStore: BranchMathEmbedStore,
    private val documentLoader: NoteDocumentLoader,
) {
    /**
     * The returned preview input builds the branch's ink when called. The repository calls it
     * after the write is mirrored and acknowledged: building ink is not part of the write, and
     * failing to build it must not fail the write.
     */
    fun saveMathWidgets(noteId: Long, branchId: String, widgets: List<MathWidget>): () -> NotePreviewContent = sharedContentStore.mathTransaction(noteId) {
        val pages = branchPageContentStore.loadPageContents(noteId, branchId)
        // With each source page's coordinates and existence: without them the thumbnail drew a polar page's embed
        // on a rectangular grid, and an embed of a page without widgets as "Math source missing".
        val resolvedWidgets = resolveMathEmbedWidgets(widgets.map { it.withResolvedNotePageIdentity(pages) },
            sharedContentStore.readMathPageSettings(noteId))
        sharedContentStore.writeMathWorkspaceWidgets(noteId, resolvedWidgets)
        branchMathEmbedStore.writeWidgets(noteId, branchId, resolvedWidgets)
        return@mathTransaction {
            NotePreviewContent(
                strokes = strokeBranchStore.readMergedStrokes(noteId, branchId),
                pageContents = pages,
                mathWidgets = resolvedWidgets,
            )
        }
    }

    fun saveMathWidgetsForPages(
        noteId: Long,
        branchId: String,
        pageIds: Set<Long>,
        widgets: List<MathWidget>,
    ): () -> NotePreviewContent = sharedContentStore.mathTransaction(noteId) {
        val pages = branchPageContentStore.loadPageContents(noteId, branchId)
        val validPageIds = pageIds.intersect(pages.mapTo(hashSetOf(), PageContentData::pageId))
        val existing = branchMathEmbedStore.readWidgets(noteId, branchId)
        val merged = existing.filterNot { it.withResolvedNotePageIdentity(pages).notePageId in validPageIds } +
            widgets.map { it.withResolvedNotePageIdentity(pages) }
                .filter { it.isRenderableOnMainNote() && it.notePageId in validPageIds }
        // The Canvas has only a subset of the note in memory. Resolve embeds against the
        // note-owned workspace, but never replace another page (or workspace) with that subset.
        return@mathTransaction saveMathWidgets(noteId, branchId, sharedContentStore.readMathWorkspaceWidgets(noteId) + merged)
    }

    fun loadMathWidgets(noteId: Long, branchId: String): List<MathWidget> =
        documentLoader.loadResolvedMathWidgets(noteId, branchId, branchPageContentStore.loadPageContents(noteId, branchId))

    fun loadMathWorkspaces(noteId: Long): List<MathWorkspaceData> = sharedContentStore.readMathWorkspaces(noteId)

    fun loadMathWorkspacePages(noteId: Long, workspaceId: Long): List<MathWorkspacePageData> =
        sharedContentStore.readMathWorkspacePages(noteId, workspaceId)

    fun saveMathPageCoordinates(noteId: Long, workspaceId: Long, workspacePageId: Long,
        coordinates: com.lavacrafter.notes.math.MathCoordinateSettings?): MathWorkspacePageData =
        sharedContentStore.writeMathPageCoordinates(noteId, workspaceId, workspacePageId, coordinates)

    fun ensureDefaultMathWorkspacePage(noteId: Long): MathWorkspacePageData =
        sharedContentStore.ensureDefaultMathWorkspace(noteId)

    fun createMathWorkspace(noteId: Long, name: String): MathWorkspaceData =
        sharedContentStore.createMathWorkspace(noteId, name)

    fun createMathWorkspacePage(noteId: Long, workspaceId: Long, name: String?): MathWorkspacePageData =
        sharedContentStore.createMathWorkspacePage(noteId, workspaceId, name)

    fun loadMathWorkspaceWidgets(noteId: Long, workspaceId: Long, workspacePageId: Long): List<MathWidget> =
        sharedContentStore.readMathWorkspaceWidgets(noteId).filter {
            it.workspaceId == workspaceId && it.workspacePageId == workspacePageId
        }

    suspend fun saveMathWorkspaceWidgets(
        noteId: Long,
        workspaceId: Long,
        workspacePageId: Long,
        widgets: List<MathWidget>,
        previewBranchId: String,
    ): () -> NotePreviewContent {
        saveMathWorkspaceContent(noteId, workspaceId, workspacePageId, widgets)
        return { previewContentForBranch(noteId, previewBranchId) }
    }

    fun saveMathWorkspaceContent(
        noteId: Long,
        workspaceId: Long,
        workspacePageId: Long,
        widgets: List<MathWidget>,
        beforeWrite: (widgetsChanged: Boolean) -> Unit = {},
    ) {
        sharedContentStore.writeWorkspacePageWidgets(noteId, workspaceId, workspacePageId, widgets, beforeWrite)
    }

    suspend fun deleteMathWorkspace(
        noteId: Long,
        workspaceId: Long,
        confirmReferencedEmbeds: Boolean,
    ): MathWorkspaceDeleteResult {
        val branches = branchStore.ensureBranches(noteId)
        val referenceCount = branches.sumOf { branch ->
            branchMathEmbedStore.referencesWorkspacePage(noteId, branch.branchId, workspaceId).size
        }
        if (referenceCount > 0 && !confirmReferencedEmbeds) {
            return MathWorkspaceDeleteResult(false, referenceCount, requiresConfirmation = true)
        }
        branches.forEach { branch ->
            branchMathEmbedStore.deleteWorkspaceReferences(noteId, branch.branchId, workspaceId)
        }
        sharedContentStore.deleteMathWorkspaceSource(noteId, workspaceId)
        return MathWorkspaceDeleteResult(true, referenceCount)
    }

    suspend fun deleteMathWorkspacePage(
        noteId: Long,
        workspaceId: Long,
        workspacePageId: Long,
        confirmReferencedEmbeds: Boolean,
    ): MathWorkspaceDeleteResult {
        val branches = branchStore.ensureBranches(noteId)
        val referenceCount = branches.sumOf { branch ->
            branchMathEmbedStore.referencesWorkspacePage(noteId, branch.branchId, workspaceId, workspacePageId).size
        }
        if (referenceCount > 0 && !confirmReferencedEmbeds) {
            return MathWorkspaceDeleteResult(false, referenceCount, requiresConfirmation = true)
        }
        branches.forEach { branch ->
            branchMathEmbedStore.deleteWorkspaceReferences(noteId, branch.branchId, workspaceId, workspacePageId)
        }
        sharedContentStore.deleteMathWorkspacePageSource(noteId, workspaceId, workspacePageId)
        return MathWorkspaceDeleteResult(true, referenceCount)
    }

    fun saveMathWidgetsForPage(
        noteId: Long,
        branchId: String,
        pageIndex: Int,
        widgets: List<MathWidget>,
    ): () -> NotePreviewContent = sharedContentStore.mathTransaction(noteId) {
        val pages = branchPageContentStore.loadPageContents(noteId, branchId)
        val pageId = pages.getOrNull(pageIndex)?.pageId
        val existingBranchWidgets = branchMathEmbedStore.readWidgets(noteId, branchId)
        val mergedBranchWidgets = existingBranchWidgets.filterNot { widget ->
            if (pageId != null) widget.notePageId == pageId else widget.notePageIndexForCanvas() == pageIndex
        } + widgets.map { it.withResolvedNotePageIdentity(pages) }
        branchMathEmbedStore.writeWidgets(noteId, branchId, mergedBranchWidgets)
        val pageSettings = sharedContentStore.readMathPageSettings(noteId)
        return@mathTransaction {
            NotePreviewContent(
                strokes = strokeBranchStore.readMergedStrokes(noteId, branchId),
                pageContents = pages,
                mathWidgets = resolveMathEmbedWidgets(mergedBranchWidgets, pageSettings),
            )
        }
    }

    internal fun previewContentForBranch(noteId: Long, branchId: String): NotePreviewContent {
        val pages = branchPageContentStore.loadPageContents(noteId, branchId)
        return NotePreviewContent(
            strokes = strokeBranchStore.readMergedStrokes(noteId, branchId),
            pageContents = pages,
            mathWidgets = resolveMathEmbedWidgets(branchMathEmbedStore.readWidgets(noteId, branchId), sharedContentStore.readMathPageSettings(noteId)),
        )
    }
}

private fun MathWidget.withResolvedNotePageIdentity(pages: List<PageContentData>): MathWidget {
    val noteIndex = notePageIndexForCanvas() ?: return this
    val resolvedPageId = notePageId ?: pages.getOrNull(noteIndex)?.pageId ?: return this
    val resolvedPageIndex = pages.indexOfFirst { it.pageId == resolvedPageId }.takeIf { it >= 0 } ?: noteIndex
    return copy(
        notePageId = resolvedPageId,
        pageIndex = notePageIndexToStoredMathPageIndex(resolvedPageIndex),
    )
}
