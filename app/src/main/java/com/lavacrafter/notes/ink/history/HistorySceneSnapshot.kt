package com.lavacrafter.notes.ink.history

import android.graphics.RectF
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.performance.CanvasPerformanceMetrics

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
        if (previous == null) {
            CanvasPerformanceMetrics.recordHistoryFullCapture()
        } else {
            CanvasPerformanceMetrics.recordHistoryDeltaCapture()
        }
        val drawingData = state.drawingData ?: return null
        val identity = identityFor(state) ?: return null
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
        val readLock = drawingData.lock.readLock()
        readLock.lock()
        try {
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
                val ownBounds = StrokeSpaceHelper.strokeBoundsInOwnSpace(stroke)?.let(::RectF)
                val copiedStroke = stroke.copy(
                    bounds = ownBounds,
                    // Raster and fallback transforms do not consume raw points; bounds are frozen above.
                    points = emptyList(),
                )
                val pageRect = page.documentRect.toRectF()
                val documentBounds = StrokeSpaceHelper.strokeBoundsInDocument(copiedStroke, pageRect)
                    ?.let(HistoryRect::from)
                strokesByPage.getValue(page.pageId) += HistoryStrokeSnapshot(
                    stroke = copiedStroke,
                    documentBounds = documentBounds,
                    sourceInstanceId = System.identityHashCode(stroke),
                )
            }
        } finally {
            readLock.unlock()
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
                    strokes = strokesByPage.getValue(page.pageId).toList(),
                )
            },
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
