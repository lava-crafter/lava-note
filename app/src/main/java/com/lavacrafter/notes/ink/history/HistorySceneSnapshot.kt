package com.lavacrafter.notes.ink.history

import android.graphics.RectF
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.manager.Stroke

/** Captures committed ink once before any raster request leaves the UI-side render adapter. */
internal object HistorySceneSnapshotFactory {
    fun identityFor(state: InkHistoryRenderState): HistoryContentIdentity? {
        val drawingData = state.drawingData ?: return null
        val baseGeometrySignature = state.pageLayout?.renderSignature ?: run {
            val dimensions = state.canvasDimensions ?: state.canvasConfig.dimensions
            31 * (dimensions?.width ?: 0) + (dimensions?.height ?: 0)
        }
        val geometrySignature = 31 * baseGeometrySignature + state.viewportTransform.invertYAxis.hashCode()
        return HistoryContentIdentity(
            noteId = state.noteId,
            branchId = state.activeBranchId,
            sourceInstanceId = System.identityHashCode(drawingData),
            contentRevision = state.contentRevision,
            hiddenStrokeIds = state.hiddenStrokeIds.sorted(),
            geometrySignature = geometrySignature,
        )
    }

    fun capture(
        state: InkHistoryRenderState,
        previous: HistoryInkSceneSnapshot? = null,
    ): HistoryInkSceneSnapshot? {
        val drawingData = state.drawingData ?: return null
        val identity = identityFor(state) ?: return null
        captureProvenAppend(state, previous, identity)?.let { return it }
        val pageGeometry = when {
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

            else -> return null
        }
        if (pageGeometry.isEmpty()) return HistoryInkSceneSnapshot(
            identity = identity,
            sceneGeneration = state.sceneGeneration,
            invertYAxis = state.viewportTransform.invertYAxis,
            pages = emptyList(),
        )

        val byPageId = pageGeometry.associateBy(CapturedPageGeometry::pageId)
        val byPageIndex = pageGeometry.associateBy(CapturedPageGeometry::pageIndex)
        val hiddenStrokeIds = state.hiddenStrokeIds
        val reusableSnapshots = previous?.takeIf { previousScene ->
            previousScene.identity.copy(contentRevision = identity.contentRevision) == identity
        }?.strokeSnapshotsById().orEmpty()
        val strokesByPage = pageGeometry.associate { it.pageId to ArrayList<HistoryStrokeSnapshot>() }
        synchronized(drawingData.lock) {
            drawingData.strokes.forEach { stroke ->
                if (stroke.id in hiddenStrokeIds) return@forEach
                val page = (
                    if (stroke.pageId != 0L) byPageId[stroke.pageId] else byPageIndex[stroke.pageIndex]
                    ) ?: return@forEach
                val reusable = reusableSnapshots[stroke.id]?.takeIf { snapshot ->
                    snapshot.sourceInstanceId == System.identityHashCode(stroke)
                }
                if (reusable != null) {
                    strokesByPage.getValue(page.pageId) += reusable
                    return@forEach
                }
                strokesByPage.getValue(page.pageId) += captureStroke(stroke, page.documentRect)
            }
        }

        return HistoryInkSceneSnapshot(
            identity = identity,
            sceneGeneration = state.sceneGeneration,
            invertYAxis = state.viewportTransform.invertYAxis,
            pages = pageGeometry.map { page ->
                HistoryPageSnapshot(
                    identity = HistoryPageIdentity(
                        content = identity,
                        pageId = page.pageId,
                        pageIndex = page.pageIndex,
                        documentRect = page.documentRect,
                    ),
                    strokes = ChunkedHistoryStrokeList.from(strokesByPage.getValue(page.pageId)),
                )
            },
        )
    }

    private fun captureProvenAppend(
        state: InkHistoryRenderState,
        previous: HistoryInkSceneSnapshot?,
        identity: HistoryContentIdentity,
    ): HistoryInkSceneSnapshot? {
        val source = previous ?: return null
        if (source.identity.copy(contentRevision = identity.contentRevision) != identity) return null
        val mutation = state.historyInvalidationScope as? HistoryInvalidationScope.StrokeMutation ?: return null
        if (!mutation.appendSafeBaseAllowed || mutation.removedStrokes.isNotEmpty() || mutation.addedStrokes.isEmpty()) {
            return null
        }
        val drawingData = state.drawingData ?: return null
        return synchronized(drawingData.lock) {
            if (drawingData.contentRevision != identity.contentRevision) return@synchronized null
            val appended = drawingData.appendedStrokesSince(source.identity.contentRevision)
                ?: return@synchronized null
            val declaredIds = mutation.addedStrokes.mapTo(linkedSetOf(), Stroke::id)
            if (appended.size != mutation.addedStrokes.size ||
                appended.mapTo(linkedSetOf(), Stroke::id) != declaredIds
            ) return@synchronized null

            val pagesByStableId = source.pages.associateBy { it.identity.pageId }
            val pagesByIndex = source.pages.associateBy { it.identity.pageIndex }
            val appendedByPage = linkedMapOf<Long, MutableList<HistoryStrokeSnapshot>>()
            val appendDelta = ArrayList<HistoryAppendedStroke>(appended.size)
            appended.forEach { stroke ->
                if (stroke.id in state.hiddenStrokeIds) return@synchronized null
                val page = (
                    if (stroke.pageId != 0L) pagesByStableId[stroke.pageId] else pagesByIndex[stroke.pageIndex]
                    ) ?: return@synchronized null
                val captured = captureStroke(stroke, page.identity.documentRect)
                appendedByPage.getOrPut(page.identity.pageId, ::mutableListOf) += captured
                appendDelta += HistoryAppendedStroke(page.identity.pageId, captured)
            }

            HistoryInkSceneSnapshot(
                identity = identity,
                sceneGeneration = state.sceneGeneration,
                invertYAxis = state.viewportTransform.invertYAxis,
                pages = source.pages.map { sourcePage ->
                    val added = appendedByPage[sourcePage.identity.pageId].orEmpty()
                    HistoryPageSnapshot(
                        identity = sourcePage.identity.copy(content = identity),
                        strokes = if (added.isEmpty()) {
                            sourcePage.strokes
                        } else {
                            ChunkedHistoryStrokeList.append(sourcePage.strokes, added)
                        },
                    )
                },
                appendDelta = HistorySceneAppendDelta(source.identity, appendDelta),
            )
        }
    }

    private fun captureStroke(stroke: Stroke, pageDocumentRect: HistoryRect): HistoryStrokeSnapshot {
        val ownBounds = StrokeSpaceHelper.strokeBoundsInOwnSpace(stroke)?.let(::RectF)
        val copiedStroke = stroke.copy(
            bounds = ownBounds,
            // Raster and fallback transforms do not consume raw points; bounds are frozen above.
            points = emptyList(),
        )
        val documentBounds = StrokeSpaceHelper.strokeBoundsInDocument(copiedStroke, pageDocumentRect.toRectF())
            ?.let(HistoryRect::from)
        return HistoryStrokeSnapshot(
            stroke = copiedStroke,
            documentBounds = documentBounds,
            sourceInstanceId = System.identityHashCode(stroke),
        )
    }

    private data class CapturedPageGeometry(
        val pageId: Long,
        val pageIndex: Int,
        val documentRect: HistoryRect,
    )

    private fun HistoryInkSceneSnapshot.strokeSnapshotsById(): Map<Int, HistoryStrokeSnapshot> = pages.asSequence()
        .flatMap { it.strokes.asSequence() }
        .associateBy { it.stroke.id }
}

/** Small immutable chunks avoid copying every stroke on each proven tail append. */
private class ChunkedHistoryStrokeList private constructor(
    private val chunks: List<List<HistoryStrokeSnapshot>>,
    override val size: Int,
) : AbstractList<HistoryStrokeSnapshot>() {
    override fun get(index: Int): HistoryStrokeSnapshot {
        if (index !in indices) throw IndexOutOfBoundsException("index=$index size=$size")
        return chunks[index / CHUNK_SIZE][index % CHUNK_SIZE]
    }

    companion object {
        private const val CHUNK_SIZE = 128

        fun from(strokes: List<HistoryStrokeSnapshot>): List<HistoryStrokeSnapshot> {
            if (strokes.isEmpty()) return emptyList()
            return ChunkedHistoryStrokeList(strokes.chunked(CHUNK_SIZE), strokes.size)
        }

        fun append(
            existing: List<HistoryStrokeSnapshot>,
            appended: List<HistoryStrokeSnapshot>,
        ): List<HistoryStrokeSnapshot> {
            if (appended.isEmpty()) return existing
            if (existing.isEmpty()) return from(appended)
            val source = existing as? ChunkedHistoryStrokeList ?: from(existing) as ChunkedHistoryStrokeList
            val nextChunks = source.chunks.toMutableList()
            var consumed = 0
            val last = nextChunks.lastOrNull()
            if (last != null && last.size < CHUNK_SIZE) {
                consumed = minOf(CHUNK_SIZE - last.size, appended.size)
                nextChunks[nextChunks.lastIndex] = last + appended.take(consumed)
            }
            appended.drop(consumed).chunked(CHUNK_SIZE).forEach(nextChunks::add)
            return ChunkedHistoryStrokeList(nextChunks, existing.size + appended.size)
        }
    }
}
