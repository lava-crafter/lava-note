// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

/** Completion identity emitted only after a history tile has entered the existing tile cache. */
data class HistoryTileCachedEvent(
    val requestClass: HistoryRenderRequestClass,
    val anchorGeneration: Long,
    val sceneGeneration: Long,
    val contentRevision: Long,
    val noteId: Long?,
    val branchId: String?,
    val reuseContextSignature: String?,
    val pageId: Long,
    val scaleBucketBits: Int,
    val tileX: Int,
    val tileY: Int,
    val affectsCurrentPresentation: Boolean = false,
)

enum class HistoryRenderRequestClass {
    VisibleExact,
    ViewportCatchUp,
    ZoomOutNear,
    ZoomOutMinimumOverview,
    ZoomSafety,
    ZoomGapRecovery,
    ZoomOutProgressive,
    DirectionalPrefetch,
    OtherPrefetch,
}

internal data class HistorySnapshotUiUpdate(
    val refreshCoverageReadiness: Boolean,
    val scheduleCoveragePlan: Boolean,
    val invalidateCanvas: Boolean,
) {
    val hasWork: Boolean get() = refreshCoverageReadiness || scheduleCoveragePlan || invalidateCanvas
}

internal data class HistorySnapshotUiUpdateContext(
    val renderingActive: Boolean,
    val anchorGeneration: Long,
    val sceneGeneration: Long,
    val contentRevision: Long,
    val noteId: Long?,
    val branchId: String?,
    val reuseContextSignature: String?,
)

/** Keeps cache growth separate from the small subset of history completions that wake the UI. */
internal object HistorySnapshotUiUpdatePolicy {
    val NONE = HistorySnapshotUiUpdate(false, false, false)

    fun resolve(
        event: HistoryTileCachedEvent,
        context: HistorySnapshotUiUpdateContext,
    ): HistorySnapshotUiUpdate {
        if (!context.matches(event)) return NONE
        return when (event.requestClass) {
            HistoryRenderRequestClass.VisibleExact,
            HistoryRenderRequestClass.ViewportCatchUp,
            -> HistorySnapshotUiUpdate(true, true, true)

            HistoryRenderRequestClass.ZoomOutNear,
            HistoryRenderRequestClass.ZoomOutMinimumOverview,
            -> HistorySnapshotUiUpdate(
                refreshCoverageReadiness = true,
                scheduleCoveragePlan = true,
                invalidateCanvas = event.affectsCurrentPresentation,
            )

            HistoryRenderRequestClass.ZoomOutProgressive,
            HistoryRenderRequestClass.ZoomSafety,
            HistoryRenderRequestClass.ZoomGapRecovery,
            HistoryRenderRequestClass.DirectionalPrefetch,
            HistoryRenderRequestClass.OtherPrefetch,
            -> NONE
        }
    }

    /** A core activation is relevant even when its final tile was outside the current viewport. */
    fun coverageCoreActivated(context: HistorySnapshotUiUpdateContext): HistorySnapshotUiUpdate =
        if (context.renderingActive) HistorySnapshotUiUpdate(true, true, true) else NONE

    private fun HistorySnapshotUiUpdateContext.matches(event: HistoryTileCachedEvent): Boolean = mismatch(event, this) == null

    /** The first identity field that makes [resolve] ignore [event], or null when it matches (measurement only). */
    fun mismatch(event: HistoryTileCachedEvent, context: HistorySnapshotUiUpdateContext): String? = when {
        !context.renderingActive -> "rendering-inactive"
        context.anchorGeneration != event.anchorGeneration -> "anchor-generation"
        context.sceneGeneration != event.sceneGeneration -> "scene-generation"
        context.contentRevision != event.contentRevision -> "content-revision"
        context.noteId != event.noteId || context.branchId != event.branchId -> "note-or-branch"
        context.reuseContextSignature != event.reuseContextSignature -> "reuse-context"
        else -> null
    }
}
