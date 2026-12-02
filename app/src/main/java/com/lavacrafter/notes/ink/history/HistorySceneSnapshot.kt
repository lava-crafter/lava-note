// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import android.graphics.RectF
import android.util.Size
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.PageIndexedStrokeMutation
import com.lavacrafter.notes.data.StrokeMutationToken
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.performance.CanvasPerformanceMetrics

/** Captures committed ink once before any raster request leaves the UI-side render adapter. */
internal object HistorySceneSnapshotFactory {
    fun identityFor(state: InkHistoryRenderState): HistoryContentIdentity? {
        val drawingData = state.drawingData ?: return null
        val geometrySignature = geometrySignature(state)
        state.preparedHistoryContentIdentity?.let { prepared ->
            // The owner invalidates this value when hidden IDs change. The remaining checks make
            // accidental reuse across content/branch/geometry changes fail closed in O(1).
            if (prepared.noteId == state.noteId &&
                prepared.branchId == state.activeBranchId &&
                prepared.sourceInstanceId == System.identityHashCode(drawingData) &&
                prepared.contentRevision == state.contentRevision &&
                prepared.geometrySignature == geometrySignature
            ) return prepared
        }
        return createIdentity(
            drawingData = drawingData,
            contentRevision = state.contentRevision,
            noteId = state.noteId,
            branchId = state.activeBranchId,
            hiddenStrokeIds = state.hiddenStrokeIds,
            baseGeometrySignature = baseGeometrySignature(state),
            invertYAxis = state.viewportTransform.invertYAxis,
        )
    }

    internal fun createIdentity(
        drawingData: DrawingData,
        contentRevision: Long,
        noteId: Long?,
        branchId: String?,
        hiddenStrokeIds: Set<Int>,
        baseGeometrySignature: Int,
        invertYAxis: Boolean,
    ): HistoryContentIdentity = createIdentity(
        drawingData = drawingData,
        contentRevision = contentRevision,
        noteId = noteId,
        branchId = branchId,
        sortedHiddenStrokeIds = hiddenStrokeIds.sorted(),
        baseGeometrySignature = baseGeometrySignature,
        invertYAxis = invertYAxis,
    )

    internal fun createIdentity(
        drawingData: DrawingData,
        contentRevision: Long,
        noteId: Long?,
        branchId: String?,
        sortedHiddenStrokeIds: List<Int>,
        baseGeometrySignature: Int,
        invertYAxis: Boolean,
    ): HistoryContentIdentity = HistoryContentIdentity(
        noteId = noteId,
        branchId = branchId,
        sourceInstanceId = System.identityHashCode(drawingData),
        contentRevision = contentRevision,
        hiddenStrokeIds = sortedHiddenStrokeIds,
        geometrySignature = geometrySignature(baseGeometrySignature, invertYAxis),
    )

    internal fun baseGeometrySignature(state: InkHistoryRenderState): Int =
        state.pageLayout?.renderSignature ?: baseGeometrySignature(
            state.canvasDimensions ?: state.canvasConfig.dimensions,
        )

    internal fun baseGeometrySignature(dimensions: Size?): Int =
        31 * (dimensions?.width ?: 0) + (dimensions?.height ?: 0)

    internal fun geometrySignature(baseGeometrySignature: Int, invertYAxis: Boolean): Int =
        31 * baseGeometrySignature + invertYAxis.hashCode()

    fun capture(
        state: InkHistoryRenderState,
        previous: HistoryInkSceneSnapshot? = null,
    ): HistoryInkSceneSnapshot? {
        val drawingData = state.drawingData ?: return null
        val identity = identityFor(state) ?: return null
        val pageGeometry = capturePageGeometry(state) ?: return null
        val readLock = drawingData.lock.readLock()
        readLock.lock()
        try {
            // Never attach a newer authoritative stroke list to an older render identity. The
            // next invalidation will publish a state carrying the matching revision.
            if (drawingData.contentRevision != state.contentRevision) return null
            if (previous != null) {
                captureIncremental(state, drawingData, identity, pageGeometry, previous)?.let { scene ->
                    CanvasPerformanceMetrics.recordHistoryDeltaCapture()
                    return scene
                }
            }
            CanvasPerformanceMetrics.recordHistoryFullCapture()
            return captureFull(state, drawingData, identity, pageGeometry, previous)
        } finally {
            readLock.unlock()
        }
    }

    private fun captureIncremental(
        state: InkHistoryRenderState,
        drawingData: DrawingData,
        identity: HistoryContentIdentity,
        pageGeometry: List<CapturedPageGeometry>,
        previous: HistoryInkSceneSnapshot,
    ): HistoryInkSceneSnapshot? {
        val mutation = state.historyInvalidationScope as? HistoryInvalidationScope.StrokeMutation ?: return null
        if (previous.identity.copy(
                contentRevision = identity.contentRevision,
                hiddenStrokeIds = identity.hiddenStrokeIds,
            ) != identity ||
            previous.invertYAxis != state.viewportTransform.invertYAxis ||
            !samePageGeometry(previous, pageGeometry)
        ) return null
        // A hidden-set change has no journal entry; it is accepted only as declared, from exactly the previous
        // scene's hidden IDs to this identity's (#164).
        val hiddenChanged = previous.identity.hiddenStrokeIds != identity.hiddenStrokeIds
        val hiddenChange = mutation.hiddenChange
        if (if (hiddenChange == null) hiddenChanged
            else hiddenChange.before != previous.identity.hiddenStrokeIds || hiddenChange.after != identity.hiddenStrokeIds
        ) return null

        val mutationSnapshot = drawingData.strokes.historyMutationsSince(previous.sourceMutationVersion) ?: return null
        if ((mutationSnapshot.mutations.isEmpty() && !hiddenChanged) ||
            mutationSnapshot.mutations.any { it is PageIndexedStrokeMutation.Full }
        ) return null

        val journalAdded = mutationSnapshot.mutations.flatMap { entry ->
            (entry as? PageIndexedStrokeMutation.Appended)?.strokes.orEmpty()
        }
        val journalRemoved = mutationSnapshot.mutations.flatMap { entry ->
            (entry as? PageIndexedStrokeMutation.Removed)?.strokes.orEmpty()
        }
        val declaredAdded = mutation.addedStrokes.map { it.historyMutationIdentity() }
        val declaredRemoved = mutation.removedStrokes.map { it.historyMutationIdentity() }
        if (journalAdded.map { it.identity() } != declaredAdded ||
            journalRemoved.map { it.identity() } != declaredRemoved ||
            mutationSnapshot.strokeCount != previous.sourceStrokeCount + journalAdded.size - journalRemoved.size
        ) return null

        val hiddenStrokeIds = state.hiddenStrokeIds
        val previousHiddenStrokeIds = if (hiddenChanged) previous.identity.hiddenStrokeIds.toHashSet() else hiddenStrokeIds
        val pagePositionById = pageGeometry.indices.associateBy { pageGeometry[it].pageId }
        val pagePositionByIndex = pageGeometry.indices.associateBy { pageGeometry[it].pageIndex }
        val pageChunks = previous.pages.map { page ->
            page.chunkedStrokes().chunks.toMutableList()
        }

        data class PendingAddition(
            val pagePosition: Int,
            val snapshot: HistoryStrokeSnapshot,
        )

        val pendingAdditions = ArrayList<PendingAddition>()
        mutation.addedStrokes.zip(journalAdded).forEach { (stroke, token) ->
            if (stroke.id in hiddenStrokeIds) return@forEach
            val pagePosition = resolvePagePosition(stroke, pagePositionById, pagePositionByIndex)
                ?: return@forEach
            val snapshot = captureStroke(stroke, pageGeometry[pagePosition], token.sourceOrder)
            pendingAdditions += PendingAddition(pagePosition, snapshot)
        }

        data class PendingRemoval(val pagePosition: Int, val chunkIndex: Int, val snapshot: HistoryStrokeSnapshot)
        val pendingRemovals = ArrayList<PendingRemoval>()
        val additionsByOrder = pendingAdditions.associateBy { it.snapshot.sourceOrder }
        val removedAdditionOrders = hashSetOf<Long>()
        // The journal order proves that a transient added stroke existed before its removal.
        val liveAddedOrders = hashSetOf<Long>()
        mutationSnapshot.mutations.forEach { entry ->
            when (entry) {
                is PageIndexedStrokeMutation.Appended -> entry.strokes.forEach { liveAddedOrders += it.sourceOrder }
                is PageIndexedStrokeMutation.Removed -> entry.strokes.forEach { token ->
                    val added = additionsByOrder[token.sourceOrder]
                    if (added != null) {
                        if (!liveAddedOrders.remove(token.sourceOrder) || !removedAdditionOrders.add(token.sourceOrder) ||
                            added.snapshot.stroke.id != token.id || added.snapshot.sourceInstanceId != token.sourceInstanceId
                        ) return null
                    }
                }
                is PageIndexedStrokeMutation.Full -> return null
            }
        }
        mutation.removedStrokes.zip(journalRemoved).forEach { (stroke, token) ->
            val pagePosition = resolvePagePosition(stroke, pagePositionById, pagePositionByIndex) ?: return@forEach
            val located = previous.pages[pagePosition].chunkedStrokes().findBySourceOrder(token.sourceOrder)
            val transient = additionsByOrder[token.sourceOrder]
            // A stroke hidden in the previous scene (or added hidden in this step) was never in it. A stroke hidden
            // only now was, and leaves it as an ordinary removal. A committed lasso move removes strokes that were
            // hidden while they moved.
            if ((stroke.id in previousHiddenStrokeIds || stroke.id in hiddenStrokeIds) &&
                located == null && transient == null
            ) return@forEach
            val snapshot = (located?.second ?: transient?.snapshot)?.takeIf {
                it.stroke.id == stroke.id && it.sourceInstanceId == System.identityHashCode(stroke)
            } ?: return null
            pendingRemovals += PendingRemoval(pagePosition, located?.first ?: -1, snapshot)
        }

        // Hidden-set change (#164): newly hidden strokes leave the scene, newly shown ones re-enter it at their own
        // history order. Strokes this step's journal already removed or added are handled above.
        val pendingInsertions = ArrayList<PendingAddition>()
        if (hiddenChanged) {
            val journalIds = mutation.addedStrokes.mapTo(hashSetOf()) { it.id }
                .also { ids -> mutation.removedStrokes.mapTo(ids) { it.id } }
            val newlyHidden = hiddenStrokeIds.filterTo(hashSetOf()) { it !in previousHiddenStrokeIds && it !in journalIds }
            val newlyShown = previousHiddenStrokeIds.filterTo(hashSetOf()) { it !in hiddenStrokeIds && it !in journalIds }
            drawingData.strokes.historyStrokesById(newlyHidden + newlyShown).forEach { stroke ->
                val pagePosition = resolvePagePosition(stroke, pagePositionById, pagePositionByIndex) ?: return@forEach
                val sourceOrder = drawingData.strokes.historyOrderFor(stroke) ?: return null
                val located = previous.pages[pagePosition].chunkedStrokes().findBySourceOrder(sourceOrder)
                    ?.takeIf { (_, it) -> it.stroke.id == stroke.id && it.sourceInstanceId == System.identityHashCode(stroke) }
                if (stroke.id in newlyHidden) {
                    val (chunkIndex, snapshot) = located ?: return null
                    pendingRemovals += PendingRemoval(pagePosition, chunkIndex, snapshot)
                } else {
                    if (located != null) return null
                    pendingInsertions += PendingAddition(pagePosition, captureStroke(stroke, pageGeometry[pagePosition], sourceOrder))
                }
            }
        }

        val removedMutations = ArrayList<HistorySceneStrokeMutation>(pendingRemovals.size)
        pendingRemovals.groupBy { it.pagePosition to it.chunkIndex }.forEach { (location, removals) ->
            val (pagePosition, chunkIndex) = location
            if (chunkIndex >= 0) {
                val removedOrders = removals.mapTo(hashSetOf()) { it.snapshot.sourceOrder }
                val replacement = pageChunks[pagePosition][chunkIndex].filterNot { it.sourceOrder in removedOrders }
                pageChunks[pagePosition][chunkIndex] = replacement
            }
            removals.forEach { removal ->
                removedMutations += HistorySceneStrokeMutation(
                    pageId = pageGeometry[pagePosition].pageId,
                    pageDocumentRect = pageGeometry[pagePosition].documentRect,
                    stroke = removal.snapshot,
                )
            }
        }

        val addedMutations = ArrayList<HistorySceneStrokeMutation>(pendingAdditions.size + pendingInsertions.size)
        pendingInsertions.sortedBy { it.snapshot.sourceOrder }.forEach { insertion ->
            val pagePosition = insertion.pagePosition
            addedMutations += HistorySceneStrokeMutation(
                pageGeometry[pagePosition].pageId, pageGeometry[pagePosition].documentRect, insertion.snapshot)
            insertInHistoryOrder(pageChunks[pagePosition], insertion.snapshot)
        }
        pendingAdditions.groupBy { it.pagePosition }.forEach { (pagePosition, additions) ->
            val chunks = pageChunks[pagePosition]
            additions.forEach { addition ->
                addedMutations += HistorySceneStrokeMutation(
                    pageGeometry[pagePosition].pageId, pageGeometry[pagePosition].documentRect, addition.snapshot)
                if (addition.snapshot.sourceOrder in removedAdditionOrders) return@forEach
                var chunkIndex = chunks.lastIndex
                if (chunkIndex < 0 || chunks[chunkIndex].size >= HistoryChunkedStrokeList.CHUNK_SIZE) {
                    chunks.add(emptyList())
                    chunkIndex = chunks.lastIndex
                }
                val replacement = chunks[chunkIndex] + addition.snapshot
                chunks[chunkIndex] = replacement
            }
        }

        val pages = pageGeometry.mapIndexed { pagePosition, geometry ->
            HistoryPageSnapshot(
                identity = HistoryPageIdentity(
                    content = identity,
                    pageId = geometry.pageId,
                    pageIndex = geometry.pageIndex,
                    documentRect = geometry.documentRect,
                ),
                strokes = HistoryChunkedStrokeList.fromChunks(pageChunks[pagePosition], previous.pages[pagePosition].chunkedStrokes()),
            )
        }
        return HistoryInkSceneSnapshot(
            identity = identity,
            sceneGeneration = state.sceneGeneration,
            invertYAxis = state.viewportTransform.invertYAxis,
            pages = pages,
            sourceMutationVersion = mutationSnapshot.version,
            sourceStrokeCount = mutationSnapshot.strokeCount,
            mutationFromPrevious = HistorySceneMutation(
                added = addedMutations,
                removed = removedMutations,
            ),
        )
    }

    private fun captureFull(
        state: InkHistoryRenderState,
        drawingData: DrawingData,
        identity: HistoryContentIdentity,
        pageGeometry: List<CapturedPageGeometry>,
        previous: HistoryInkSceneSnapshot?,
    ): HistoryInkSceneSnapshot {
        val byPageId = pageGeometry.indices.associateBy { pageGeometry[it].pageId }
        val byPageIndex = pageGeometry.indices.associateBy { pageGeometry[it].pageIndex }
        val hiddenStrokeIds = state.hiddenStrokeIds
        val strokesByPage = pageGeometry.map { ArrayList<HistoryStrokeSnapshot>() }
        val reusablePrevious = previous?.takeIf { oldScene ->
            oldScene.identity.copy(contentRevision = identity.contentRevision) == identity &&
                oldScene.invertYAxis == state.viewportTransform.invertYAxis &&
                samePageGeometry(oldScene, pageGeometry)
        }
        drawingData.strokes.forEach { stroke ->
            if (stroke.id in hiddenStrokeIds) return@forEach
            val pagePosition = resolvePagePosition(stroke, byPageId, byPageIndex) ?: return@forEach
            val sourceOrder = drawingData.strokes.historyOrderFor(stroke) ?: Long.MAX_VALUE
            val reusable = reusableSnapshot(reusablePrevious, pagePosition, stroke, sourceOrder)
            strokesByPage[pagePosition] += reusable
                ?: captureStroke(stroke, pageGeometry[pagePosition], sourceOrder)
        }

        val pages = pageGeometry.mapIndexed { pagePosition, geometry ->
            val chunked = HistoryChunkedStrokeList.from(strokesByPage[pagePosition])
            HistoryPageSnapshot(
                identity = HistoryPageIdentity(
                    content = identity,
                    pageId = geometry.pageId,
                    pageIndex = geometry.pageIndex,
                    documentRect = geometry.documentRect,
                ),
                strokes = chunked,
            )
        }
        return HistoryInkSceneSnapshot(
            identity = identity,
            sceneGeneration = state.sceneGeneration,
            invertYAxis = state.viewportTransform.invertYAxis,
            pages = pages,
            sourceMutationVersion = drawingData.strokes.historyMutationVersion(),
            sourceStrokeCount = drawingData.strokes.size,
        )
    }

    /** Chunks stay sorted by source order (`findBySourceOrder` relies on it); an emptied chunk is skipped. */
    private fun insertInHistoryOrder(chunks: MutableList<List<HistoryStrokeSnapshot>>, snapshot: HistoryStrokeSnapshot) {
        val order = snapshot.sourceOrder
        val chunkIndex = chunks.indices.firstOrNull { index -> chunks[index].lastOrNull()?.let { it.sourceOrder > order } == true }
        if (chunkIndex == null) {
            val last = chunks.indices.lastOrNull { chunks[it].isNotEmpty() }
            if (last == null || chunks[last].size >= HistoryChunkedStrokeList.CHUNK_SIZE) chunks.add(listOf(snapshot))
            else chunks[last] = chunks[last] + snapshot
            return
        }
        val chunk = chunks[chunkIndex]
        val position = chunk.indexOfFirst { it.sourceOrder > order }
        val merged = chunk.subList(0, position) + snapshot + chunk.subList(position, chunk.size)
        // A chunk emptied by hiding is dropped from the scene, so its strokes come back into a neighbour. Split rather
        // than let repeated hide/show cycles merge chunks into ever coarser query regions.
        if (merged.size <= HistoryChunkedStrokeList.CHUNK_SIZE) {
            chunks[chunkIndex] = merged
        } else {
            val half = merged.size / 2
            chunks[chunkIndex] = merged.subList(0, half)
            chunks.add(chunkIndex + 1, merged.subList(half, merged.size))
        }
    }

    private fun reusableSnapshot(
        previous: HistoryInkSceneSnapshot?,
        pagePosition: Int,
        stroke: Stroke,
        sourceOrder: Long,
    ): HistoryStrokeSnapshot? {
        val page = previous?.pages?.getOrNull(pagePosition) ?: return null
        return page.chunkedStrokes().findBySourceOrder(sourceOrder)?.second?.takeIf { snapshot ->
            snapshot.stroke.id == stroke.id && snapshot.sourceInstanceId == System.identityHashCode(stroke)
        }
    }

    private fun captureStroke(
        stroke: Stroke,
        page: CapturedPageGeometry,
        sourceOrder: Long,
    ): HistoryStrokeSnapshot {
        val ownBounds = StrokeSpaceHelper.strokeBoundsInOwnSpace(stroke)?.let(::RectF)
        val copiedStroke = stroke.copy(
            bounds = ownBounds,
            // Raster and fallback transforms do not consume raw points; bounds are frozen above.
            points = emptyList(),
        )
        val documentBounds = StrokeSpaceHelper.strokeBoundsInDocument(copiedStroke, page.documentRect.toRectF())
            ?.let(HistoryRect::from)
        return HistoryStrokeSnapshot(
            stroke = copiedStroke,
            documentBounds = documentBounds,
            sourceInstanceId = System.identityHashCode(stroke),
            sourceOrder = sourceOrder,
        )
    }

    private fun capturePageGeometry(state: InkHistoryRenderState): List<CapturedPageGeometry>? = when {
        state.pageLayout != null -> state.pageLayout.orderedPageSpecs().map { pageSpec ->
            CapturedPageGeometry(
                pageId = pageSpec.pageId,
                pageIndex = pageSpec.index,
                documentRect = HistoryRect.from(state.pageLayout.pageRect(pageSpec)),
            )
        }
        state.canvasDimensions != null || state.canvasConfig.dimensions != null -> {
            val dimensions = state.canvasDimensions ?: checkNotNull(state.canvasConfig.dimensions)
            listOf(
                CapturedPageGeometry(
                    pageId = 0L,
                    pageIndex = 0,
                    documentRect = HistoryRect(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat()),
                ),
            )
        }
        else -> null
    }

    private fun samePageGeometry(
        previous: HistoryInkSceneSnapshot,
        current: List<CapturedPageGeometry>,
    ): Boolean = previous.pages.size == current.size && current.indices.all { index ->
        val old = previous.pages[index].identity
        val next = current[index]
        old.pageId == next.pageId && old.pageIndex == next.pageIndex && old.documentRect == next.documentRect
    }

    private fun resolvePagePosition(
        stroke: Stroke,
        byPageId: Map<Long, Int>,
        byPageIndex: Map<Int, Int>,
    ): Int? = if (stroke.pageId != 0L) byPageId[stroke.pageId] else byPageIndex[stroke.pageIndex]

    private fun Stroke.historyMutationIdentity(): Pair<Int, Int> = id to System.identityHashCode(this)

    private fun StrokeMutationToken.identity(): Pair<Int, Int> = id to sourceInstanceId

    private fun geometrySignature(state: InkHistoryRenderState): Int =
        geometrySignature(baseGeometrySignature(state), state.viewportTransform.invertYAxis)

    private data class CapturedPageGeometry(
        val pageId: Long,
        val pageIndex: Int,
        val documentRect: HistoryRect,
    )
}
