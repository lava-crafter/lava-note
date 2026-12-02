// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.util.Log
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.notePageIndexForCanvas
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import com.lavacrafter.notes.math.resolveMathEmbedWidgets

/** Loads and reconciles one branch while the repository owns locking and dispatching. */
internal class NoteDocumentLoader(
    private val branchContentMutationCoordinator: BranchContentMutationCoordinator,
    private val strokeBranchStore: StrokeBranchStore,
    private val branchMathEmbedStore: BranchMathEmbedStore,
    private val sharedContentStore: SharedNoteContentStore,
    private val strokeManager: StrokeManager,
) {
    fun load(
        noteId: Long,
        branchId: String,
        noteBranches: List<NoteBranchMeta>,
    ): NoteLoadResult = loadData(noteId, branchId, noteBranches).build()

    /**
     * Reads and reconciles [branchId] and moves the stroke ID allocator past it, without building
     * native ink (#141 PR8): the caller holds the note lock for this and calls
     * [PendingNoteLoad.build] after releasing it.
     */
    fun loadData(
        noteId: Long,
        branchId: String,
        noteBranches: List<NoteBranchMeta>,
    ): PendingNoteLoad {
        require(noteBranches.any { it.branchId == branchId }) {
            "Unknown branch $branchId for note $noteId"
        }
        val branchContent = branchContentMutationCoordinator.loadAndReconcile(noteId, branchId)
        val pageContents = branchContent.pages
        val pageIndexById = pageContents.mapIndexed { index, page -> page.pageId to index }.toMap()
        Log.d(TAG, "load start noteId=$noteId branchId=$branchId")
        val strokeData = strokeBranchStore.readMergedStrokeData(noteId, branchId).values.toList()
        val operations = strokeBranchStore.readOperations(noteId, branchId)
        val mathWidgets = loadResolvedMathWidgets(noteId, branchId, pageContents)
        val imageObjects = branchContent.images.map { image ->
            val pageId = image.pageId.takeIf { it > 0L }
                ?: pageContents.getOrNull(image.pageIndex)?.pageId
                ?: 0L
            image.copy(pageId = pageId, pageIndex = pageIndexById[pageId] ?: image.pageIndex)
        }
        // From the stored IDs, which include any stroke the build later drops.
        val maxStrokeId = strokeBranchStore
            .maxPersistedStrokeId(noteId, noteBranches.map { it.branchId })
            .coerceAtLeast(strokeData.maxOfOrNull { it.id } ?: 0)
        strokeManager.ensureNextIdAtLeast(maxStrokeId + 1)
        Log.d(
            TAG,
            "load read noteId=$noteId branchId=$branchId strokeData=${strokeData.size} math=${mathWidgets.size} pageContents=${pageContents.size} images=${imageObjects.size} ops=${operations.size} (${operationSummary(operations)})",
        )
        return PendingNoteLoad(noteId, branchId, noteBranches, strokeData, mathWidgets, pageContents, imageObjects, operations.size)
    }

    /** A branch read by [loadData]; [build] reads nothing and needs no lock. */
    inner class PendingNoteLoad(
        private val noteId: Long,
        private val branchId: String,
        private val noteBranches: List<NoteBranchMeta>,
        private val strokeData: List<StrokeData>,
        val mathWidgets: List<MathWidget>,
        val pageContents: List<PageContentData>,
        val imageObjects: List<ImageObjectData>,
        val pendingOperationCount: Int,
    ) {
        fun build(): NoteLoadResult {
            val pageIndexById = pageContents.mapIndexed { index, page -> page.pageId to index }.toMap()
            val strokes = strokeBranchStore.buildStrokes(noteId, branchId, strokeData).map { stroke ->
                stroke.withCurrentPageIndex(pageContents, pageIndexById)
            }
            Log.d(
                TAG,
                "load done noteId=$noteId branchId=$branchId strokes=${strokes.size} pages=${strokePageSummary(strokes)}",
            )
            return NoteLoadResult(
                strokes = strokes,
                mathWidgets = mathWidgets,
                pageContents = pageContents,
                imageObjects = imageObjects,
                noteBranches = noteBranches,
                activeNoteBranchId = branchId,
                pendingOperationCount = pendingOperationCount,
            )
        }
    }

    fun loadResolvedMathWidgets(
        noteId: Long,
        branchId: String,
        pages: List<PageContentData>,
    ): List<MathWidget> {
        val pageIndexById = pages.mapIndexed { index, page -> page.pageId to index }.toMap()
        val branchWidgets = branchMathEmbedStore.readWidgets(noteId, branchId).map { widget ->
            val oldIndex = widget.notePageIndexForCanvas()
            val pageId = widget.notePageId ?: oldIndex?.let { pages.getOrNull(it)?.pageId }
            val newIndex = pageId?.let(pageIndexById::get)
            if (pageId != null && newIndex != null) {
                widget.copy(
                    notePageId = pageId,
                    pageIndex = notePageIndexToStoredMathPageIndex(newIndex),
                )
            } else {
                widget.copy(notePageId = pageId)
            }
        }
        return sharedContentStore.resolveMathEmbeds(noteId, branchWidgets)
    }

    private fun Stroke.withCurrentPageIndex(
        pages: List<PageContentData>,
        pageIndexById: Map<Long, Int>,
    ): Stroke {
        val resolvedPageId = pageId.takeIf { it > 0L }
            ?: pages.getOrNull(pageIndex)?.pageId
            ?: 0L
        return copy(
            pageId = resolvedPageId,
            pageIndex = pageIndexById[resolvedPageId] ?: pageIndex,
        )
    }

    private fun operationSummary(operations: List<NoteOperation>): String {
        var addCount = 0
        var removeManyCount = 0
        var clearCount = 0
        var removedIdCount = 0
        operations.forEach { operation ->
            when (operation.type) {
                OpType.ADD -> addCount += 1
                OpType.REMOVE_MANY -> {
                    removeManyCount += 1
                    removedIdCount += operation.targetIds.size
                }
                OpType.CLEAR -> clearCount += 1
            }
        }
        return "add=$addCount removeMany=$removeManyCount clear=$clearCount removeIds=$removedIdCount"
    }

    private fun strokePageSummary(strokes: List<Stroke>): String {
        if (strokes.isEmpty()) return "[]"
        return strokes
            .groupingBy(Stroke::pageIndex)
            .eachCount()
            .toSortedMap()
            .entries
            .joinToString(prefix = "[", postfix = "]") { entry -> "p${entry.key}:${entry.value}" }
    }

    private companion object {
        const val TAG = "NoteDocumentLoader"
    }
}
