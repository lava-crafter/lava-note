// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.util.Log
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager

/** Persists stroke operations; the repository owns operation branch resolution and preview policy. */
internal class StrokeMutationService(
    private val strokeManager: StrokeManager,
    private val strokeBranchStore: StrokeBranchStore,
    private val branchPageContentStore: BranchPageContentStore,
    private val branchMathEmbedStore: BranchMathEmbedStore,
) {
    fun appendAdd(noteId: Long, branchId: String, stroke: Stroke) {
        strokeBranchStore.appendAdd(
            noteId,
            branchId,
            stroke.withResolvedPageIdentity(branchPageContentStore.loadPageContents(noteId, branchId)),
        )
    }

    fun appendMutations(noteId: Long, mutations: List<BranchNoteMutation>) {
        val groupedOperations = ArrayList<Pair<String, MutableList<NoteOperation>>>()
        val pagesByBranch = mutableMapOf<String, List<PageContentData>>()
        mutations.forEach { mutation ->
            val operation = when (mutation.type) {
                OpType.ADD -> {
                    val stroke = mutation.stroke ?: return@forEach
                    val strokeData = strokeManager.toStrokeData(
                        stroke.withResolvedPageIdentity(
                            pagesByBranch.getOrPut(mutation.branchId) {
                                branchPageContentStore.loadPageContents(noteId, mutation.branchId)
                            },
                        ),
                    )
                    if (strokeData.points.isEmpty()) {
                        Log.w(TAG, "appendMutations skipped empty points noteId=$noteId branchId=${mutation.branchId} strokeId=${stroke.id}")
                        return@forEach
                    }
                    NoteOperation(type = OpType.ADD, stroke = strokeData)
                }
                OpType.REMOVE_MANY -> NoteOperation(type = OpType.REMOVE_MANY, targetIds = mutation.targetIds)
                OpType.CLEAR -> NoteOperation(type = OpType.CLEAR)
            }
            val bucket = groupedOperations.lastOrNull()?.takeIf { it.first == mutation.branchId }?.second
            if (bucket != null) bucket += operation else groupedOperations += mutation.branchId to mutableListOf(operation)
        }
        groupedOperations.forEach { (branchId, operations) ->
            strokeBranchStore.appendOperations(noteId, branchId, operations)
        }
    }

    fun appendRemoveMany(noteId: Long, branchId: String, targetIds: List<Int>) {
        strokeBranchStore.appendRemoveMany(noteId, branchId, targetIds)
    }

    fun appendClear(noteId: Long, branchId: String) {
        strokeBranchStore.appendClear(noteId, branchId)
    }

    fun compact(noteId: Long, branchId: String, strokes: List<Stroke>): NotePreviewContent {
        val pages = branchPageContentStore.loadPageContents(noteId, branchId)
        val previewStrokes = strokeBranchStore.compact(
            noteId,
            branchId,
            strokes.map { it.withResolvedPageIdentity(pages) },
        )
        return NotePreviewContent(
            strokes = previewStrokes,
            pageContents = pages,
            mathWidgets = branchMathEmbedStore.readWidgets(noteId, branchId),
        )
    }

    private companion object {
        const val TAG = "StrokeMutationService"
    }
}

private fun Stroke.withResolvedPageIdentity(pages: List<PageContentData>): Stroke {
    val resolvedPageId = pageId.takeIf { it > 0L } ?: pages.getOrNull(pageIndex)?.pageId ?: 0L
    val resolvedPageIndex = pages.indexOfFirst { it.pageId == resolvedPageId }.takeIf { it >= 0 } ?: pageIndex
    return copy(pageId = resolvedPageId, pageIndex = resolvedPageIndex)
}
