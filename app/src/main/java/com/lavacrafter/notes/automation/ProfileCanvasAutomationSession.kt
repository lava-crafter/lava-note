// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.ToolType

/** Narrow profile-only control surface backed by the real CanvasScreen state and controllers. */
internal class ProfileCanvasAutomationSession(
    val sessionId: String,
    val noteId: Long,
    val isReady: () -> Boolean,
    val isRuntimeActive: () -> Boolean,
    val strokeCount: () -> Int,
    /** Activity.dispatchTouchEvent and PixelCopy both require window, not Compose-root coordinates. */
    val surfaceBoundsInWindow: () -> RectF?,
    val writablePageBoundsInWindow: () -> RectF?,
    val selectTool: (ToolType) -> Unit,
    val undo: () -> Unit,
    val beginViewportInteraction: () -> Unit,
    val panBy: (Double, Double) -> Unit,
    val jumpToPage: (Int) -> Unit,
    val zoomBy: (Float) -> Unit,
    val endViewportInteraction: () -> Unit,
    val setReadingMode: (Boolean) -> Unit,
    val requestDraw: () -> Unit,
    /** Read-only production geometry/admission facts; never a gesture bypass. */
    val inputSnapshot: () -> Map<String, Any?> = { emptyMap() },
    val inputStateSnapshot: () -> Map<String, Any?> = inputSnapshot,
    val clearRasterCaches: () -> Map<String, Any?> = { emptyMap() },
    val eraseTargetInWindow: () -> ProfileEditTarget? = { null },
    val hasStroke: (Int) -> Boolean = { false },
    val contentRevision: () -> Long = { -1L },
    val branchId: () -> String? = { null },
    val readinessSnapshot: () -> Map<String, Any?> = { emptyMap() },
    /** Read-only IDs on one physical page; unrelated page materialization is not undo progress. */
    val strokeIdsForPage: (Long) -> Set<Int>? = { null },
)

internal data class ProfileAccountingCapture<A, L>(
    val allocator: A, val lifetime: L, val coherent: Boolean, val attempts: Int, val afterGeneration: Long,
)

/** Bounded bracketed reads, not a global render lock or fabricated coherent snapshot. */
internal fun <A, L> captureProfileAccounting(
    allocatorSnapshot: () -> A, lifetimeSnapshot: () -> L, generation: (A) -> Long,
    maxAttempts: Int = 8,
): ProfileAccountingCapture<A, L> {
    require(maxAttempts > 0)
    repeat(maxAttempts) { attempt ->
        val before = allocatorSnapshot()
        val lifetime = lifetimeSnapshot()
        val after = allocatorSnapshot()
        val coherent = generation(before) == generation(after)
        if (coherent || attempt == maxAttempts - 1)
            return ProfileAccountingCapture(before, lifetime, coherent, attempt + 1, generation(after))
    }
    error("unreachable")
}

internal data class ProfileEditTarget(val strokeId: Int, val pageId: Long, val pointInWindow: Offset)

internal fun profileScaleMatches(actual: Any?, expected: Double): Boolean =
    (actual as? Number)?.toDouble()?.let { it.isFinite() && kotlin.math.abs(it - expected) <= expected * .01 } == true

/** Identical-coordinate MOVE events may be coalesced before reaching pointer interop. */
internal fun profileEraseSweepEnd(point: Offset, left: Float, right: Float): Offset =
    point.copy(x = (if (point.x + 24f <= right) point.x + 24f else point.x - 24f).coerceIn(left, right))

/** Editing and navigation are one measured input; neither half may hide the other's failure. */
internal fun profileEditThenNavigation(edit: Map<String, Any?>, navigation: Map<String, Any?>,
    trajectory: String, editFailure: String? = null): Map<String, Any?> {
    val start = (edit["startedAtNanos"] ?: navigation["startedAtNanos"]) as Long
    val finish = navigation["finishedAtNanos"] as Long
    return navigation + mapOf("trajectoryId" to trajectory, "editInput" to edit,
        "startedAtNanos" to start, "durationMs" to (finish - start) / 1_000_000.0,
        "inputDispatchCount" to (((edit["inputDispatchCount"] as? Number)?.toInt() ?: 0) + (navigation["inputDispatchCount"] as Number).toInt()),
        "inputAccepted" to (edit["inputAccepted"] == true && navigation["inputAccepted"] == true && editFailure == null),
        "failureReason" to (edit["failureReason"] ?: editFailure ?: navigation["failureReason"]))
}

/** Eraser admission is established by the production controller, not by the deletion effect. */
internal fun profileStylusAdmissionObserved(erase: Boolean, pointerId: Int, state: Map<String, Any?>): Boolean =
    if (erase) state["selectedToolType"] == ToolType.ERASER.name && state["eraserActive"] == true &&
        state["activeInputPointerId"] == pointerId && (state["activeInputPageIndex"] as? Int)?.let { it >= 0 } == true
    else state["inputOwner"] == "Ink"

/**
 * Read-only input preparation, never called from rendering and never inserts or deletes ink.
 * A point under [obstructions] (window-space chrome drawn over the canvas) would be swallowed by
 * that chrome, so neither the start nor the sweep's end may lie within [PROFILE_CHROME_MARGIN_PX].
 */
internal fun visibleProfileEraseTarget(
    drawing: com.lavacrafter.notes.data.DrawingData,
    layout: PageLayout,
    viewport: CanvasViewportTransform,
    surface: RectF,
    obstructions: List<RectF> = emptyList(),
): ProfileEditTarget? {
    val writable = visibleWritablePageBoundsInRoot(layout, viewport, surface) ?: return null
    val first = viewport.screenToDocument(Offset.Zero)
    val last = viewport.screenToDocument(Offset(surface.width(), surface.height()))
    val visible = RectF(minOf(first.x, last.x), minOf(first.y, last.y), maxOf(first.x, last.x), maxOf(first.y, last.y))
    val lock = drawing.lock.readLock()
    lock.lock()
    try {
        for (page in layout.visiblePageSpecs(visible)) {
            val pageRect = layout.pageRect(page)
            for (stroke in drawing.strokes.strokesInPage(page.pageId, page.index, visible, pageRect)) {
                for (point in stroke.points) {
                    val document = if (stroke.coordinateSpace == com.lavacrafter.notes.model.StrokeCoordinateSpace.PageLocal)
                        Offset(point.x + pageRect.left, point.y + pageRect.top) else Offset(point.x, point.y)
                    profileEditPointInWindow(document, pageRect, viewport, surface, writable)
                        ?.takeIf { profileSweepClearOf(it, profileEraseSweepEnd(it, writable.left, writable.right), obstructions) }
                        ?.let { return ProfileEditTarget(stroke.id, page.pageId, it) }
                }
            }
        }
    } finally { lock.unlock() }
    return null
}

internal const val PROFILE_CHROME_MARGIN_PX = 16f

internal fun profileSweepClearOf(start: Offset, end: Offset, obstructions: List<RectF>): Boolean =
    obstructions.none { chrome ->
        val guarded = RectF(chrome).apply { inset(-PROFILE_CHROME_MARGIN_PX, -PROFILE_CHROME_MARGIN_PX) }
        guarded.contains(start.x, start.y) || guarded.contains(end.x, end.y)
    }

internal fun profileEditPointInWindow(document: Offset, page: RectF, viewport: CanvasViewportTransform,
                                      surface: RectF, writable: RectF): Offset? {
    if (!document.x.isFinite() || !document.y.isFinite() || !page.contains(document.x, document.y)) return null
    val local = viewport.documentToScreen(document)
    val point = Offset(local.x + surface.left, local.y + surface.top)
    return point.takeIf { writable.contains(it.x, it.y) }
}

/** A visible page region in root coordinates, excluding the document margin and page gaps. */
internal fun visibleWritablePageBoundsInRoot(
    layout: PageLayout,
    viewport: CanvasViewportTransform,
    surface: RectF,
): RectF? {
    if (surface.width() <= 0f || surface.height() <= 0f) return null
    val documentViewport = RectF(
        viewport.screenOriginDocumentX.toFloat(),
        viewport.screenOriginDocumentY.toFloat(),
        (viewport.screenOriginDocumentX + surface.width() / viewport.safeScale).toFloat(),
        (viewport.screenOriginDocumentY + surface.height() / viewport.safeScale).toFloat(),
    )
    return layout.visiblePageSpecs(documentViewport)
        .mapNotNull { spec ->
            val page = layout.pageRect(spec)
            val topLeft = viewport.documentToScreen(Offset(page.left, page.top))
            val bottomRight = viewport.documentToScreen(Offset(page.right, page.bottom))
            val visible = RectF(
                surface.left + topLeft.x, surface.top + topLeft.y,
                surface.left + bottomRight.x, surface.top + bottomRight.y,
            )
            if (!visible.intersect(surface)) return@mapNotNull null
            visible.apply { inset(32f, 32f) }.takeIf { it.width() > 96f && it.height() > 96f }
        }
        .maxByOrNull { it.width() * it.height() }
}

internal data class ProfileEditRestorationResult(val complete: Boolean, val strokeCount: Int, val undoSteps: Int)

/** Undo admission belongs to the edit, not the later, independently fallible navigation. */
internal fun profileAcceptedEraseDeletion(editAndNavigation: Map<String, Any?>,
    beforeRevision: Long, afterRevision: Long): Boolean {
    val edit = editAndNavigation["editInput"] as? Map<*, *> ?: return false
    return edit["inputAccepted"] == true && edit["targetRemoved"] == true && afterRevision > beforeRevision
}

/** Keep the terminal control marker below logcat's payload limit; raw artifacts retain details. */
internal fun profileFailureEventValues(error: String): Map<String, Any> = mapOf(
    "error" to error.take(256),
    "errorCharacters" to error.length,
    "errorTruncated" to (error.length > 256),
    "errorDetailScope" to "measurement-artifacts",
)

/** Restore only the accepted edit's new transactions, waiting for every real undo commit. */
internal suspend fun restoreProfileErasedStrokes(
    acceptedDeletion: Boolean,
    beforeStrokeCount: Int,
    maxUndoSteps: Int,
    currentStrokeCount: suspend () -> Int,
    undo: suspend () -> Unit,
    awaitProgress: suspend (Int) -> Boolean,
): ProfileEditRestorationResult {
    require(beforeStrokeCount >= 0 && maxUndoSteps >= 0)
    val initiallyDeleted = acceptedDeletion && currentStrokeCount() < beforeStrokeCount
    var steps = 0
    while (initiallyDeleted && currentStrokeCount() < beforeStrokeCount && steps < maxUndoSteps) {
        val beforeUndo = currentStrokeCount()
        undo()
        steps++
        if (!awaitProgress(beforeUndo)) break
    }
    val after = currentStrokeCount()
    return ProfileEditRestorationResult(initiallyDeleted && after == beforeStrokeCount, after, steps)
}

/** Identity-exact restoration on the edited page; never substitute newly loaded/created strokes. */
internal suspend fun restoreProfileErasedStrokeIds(
    acceptedDeletion: Boolean,
    beforeStrokeIds: Set<Int>,
    maxUndoSteps: Int,
    currentStrokeIds: suspend () -> Set<Int>,
    undo: suspend () -> Unit,
    awaitProgress: suspend (Set<Int>) -> Boolean,
): ProfileEditRestorationResult {
    require(beforeStrokeIds.isNotEmpty() && maxUndoSteps >= 0)
    val initiallyDeleted = acceptedDeletion && !currentStrokeIds().containsAll(beforeStrokeIds)
    var steps = 0
    while (initiallyDeleted && !currentStrokeIds().containsAll(beforeStrokeIds) && steps < maxUndoSteps) {
        val beforeUndo = currentStrokeIds().intersect(beforeStrokeIds)
        undo()
        steps++
        if (!awaitProgress(beforeUndo)) break
    }
    val after = currentStrokeIds()
    return ProfileEditRestorationResult(initiallyDeleted && after == beforeStrokeIds, after.size, steps)
}
