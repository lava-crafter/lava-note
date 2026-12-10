// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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
     * [widgets] as a save writes them: each tied to its page of [pages] and, with each embed's
     * source page's coordinates and existence, resolved against the workspace widgets among them.
     * Without those a thumbnail drew a polar page's embed on a rectangular grid, and an embed of a
     * page without widgets as "Math source missing". The workspace widgets among them are written
     * to the note's workspace; the caller writes the rest. Called within [SharedNoteContentStore.mathTransaction].
     */
    fun resolveAndWriteWorkspace(noteId: Long, pages: List<PageContentData>, widgets: List<MathWidget>): List<MathWidget> {
        val resolved = resolveMathEmbedWidgets(widgets.map { it.withResolvedNotePageIdentity(pages) }, sharedContentStore.readMathPageSettings(noteId))
        sharedContentStore.writeMathWorkspaceWidgets(noteId, resolved)
        return resolved
    }

    /**
     * The preview input after a math save: reads the branch's legacy page list, math (resolved
     * against the workspace) and strokes when called, after the write; the returned build makes the ink.
     */
    fun previewAfterMathSave(noteId: Long, branchId: String): NotePreviewBuild =
        legacyPreviewBuild(
            noteId,
            branchId,
            branchPageContentStore.loadPageContents(noteId, branchId),
            sharedContentStore.resolveMathEmbeds(noteId, branchMathEmbedStore.readWidgets(noteId, branchId)),
        )

    /** Reads the branch's legacy strokes now; the returned build makes their ink. */
    fun legacyPreviewBuild(
        noteId: Long,
        branchId: String,
        pages: List<PageContentData>,
        mathWidgets: List<MathWidget>,
    ): NotePreviewBuild {
        val strokeData = strokeBranchStore.readMergedStrokeData(noteId, branchId).values.toList()
        return {
            NotePreviewContent(
                strokes = strokeBranchStore.buildStrokes(noteId, branchId, strokeData),
                pageContents = pages,
                mathWidgets = mathWidgets,
            )
        }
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
    ): NotePreviewInputReader {
        saveMathWorkspaceContent(noteId, workspaceId, workspacePageId, widgets)
        return { previewBuildForBranch(noteId, previewBranchId) }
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

    internal fun previewBuildForBranch(noteId: Long, branchId: String): NotePreviewBuild =
        legacyPreviewBuild(
            noteId,
            branchId,
            branchPageContentStore.loadPageContents(noteId, branchId),
            resolveMathEmbedWidgets(branchMathEmbedStore.readWidgets(noteId, branchId), sharedContentStore.readMathPageSettings(noteId)),
        )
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
