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
    ): NoteLoadResult {
        require(noteBranches.any { it.branchId == branchId }) {
            "Unknown branch $branchId for note $noteId"
        }
        val branchContent = branchContentMutationCoordinator.loadAndReconcile(noteId, branchId)
        val pageContents = branchContent.pages
        val pageIndexById = pageContents.mapIndexed { index, page -> page.pageId to index }.toMap()
        Log.d(TAG, "load start noteId=$noteId branchId=$branchId")
        val strokes = strokeBranchStore.readMergedStrokes(noteId, branchId).map { stroke ->
            stroke.withCurrentPageIndex(pageContents, pageIndexById)
        }
        val operations = strokeBranchStore.readOperations(noteId, branchId)
        val mathWidgets = loadResolvedMathWidgets(noteId, branchId, pageContents)
        val imageObjects = branchContent.images.map { image ->
            val pageId = image.pageId.takeIf { it > 0L }
                ?: pageContents.getOrNull(image.pageIndex)?.pageId
                ?: 0L
            image.copy(pageId = pageId, pageIndex = pageIndexById[pageId] ?: image.pageIndex)
        }
        Log.d(
            TAG,
            "load done noteId=$noteId branchId=$branchId strokes=${strokes.size} pages=${strokePageSummary(strokes)} math=${mathWidgets.size} pageContents=${pageContents.size} images=${imageObjects.size} ops=${operations.size} (${operationSummary(operations)})",
        )
        val maxStrokeId = strokeBranchStore
            .maxPersistedStrokeId(noteId, noteBranches.map { it.branchId })
            .coerceAtLeast(strokes.maxOfOrNull { it.id } ?: 0)
        strokeManager.ensureNextIdAtLeast(maxStrokeId + 1)
        return NoteLoadResult(
            strokes = strokes,
            mathWidgets = mathWidgets,
            pageContents = pageContents,
            imageObjects = imageObjects,
            noteBranches = noteBranches,
            activeNoteBranchId = branchId,
            pendingOperationCount = operations.size,
        )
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
        return resolveMathEmbedWidgets(sharedContentStore.readMathWorkspaceWidgets(noteId) + branchWidgets, sharedContentStore.readMathPageSettings(noteId))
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
