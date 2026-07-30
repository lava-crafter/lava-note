package com.lavacrafter.notes.ink

import android.graphics.RectF
import com.lavacrafter.notes.canvas.render.CanvasViewportMotionSnapshot
import com.lavacrafter.notes.canvas.render.CanvasViewportMotionState

/**
 * History-specific scheduling decisions derived from the session-wide viewport motion state.
 * This deliberately owns no motion sampling or resource scheduling state.
 */
internal data class HistoryCoverageTriggerPlan(
    val updateStableAnchor: Boolean,
    val scheduleVisibleExact: Boolean,
    val scheduleCoreCoverage: Boolean,
    val scheduleProgressiveCoverage: Boolean,
    val suspendParticipantCallbacks: Boolean,
    val cacheOnlyComposition: Boolean,
)

/** Immutable geometry identity for a prepared zoom-out coverage plan. */
internal data class HistoryCoverageAnchor(
    val generation: Long,
    val viewportRect: RectF,
    val scale: Float,
    val minimumReachableScale: Float,
    /** Includes only data that changes tile geometry/reuse, never the content revision. */
    val reuseContextSignature: String,
)

internal object HistoryCoverageTriggerPolicy {
    fun resolve(
        motion: CanvasViewportMotionSnapshot,
        renderingActive: Boolean,
        environment: HistoryPrefetchEnvironment,
        deferCacheMisses: Boolean,
    ): HistoryCoverageTriggerPlan {
        if (!renderingActive || !environment.runtimeActive) {
            return suspended(cacheOnly = true)
        }

        val allowed = HistoryPrefetchExecutionPolicy.allowedPriorities(environment)
        val visibleExactAllowed = !deferCacheMisses && HistoryPrefetchPriority.VisibleExact in allowed
        val coreAllowed = !deferCacheMisses &&
            HistoryPrefetchPriority.ZoomOutNearCoverage in allowed &&
            HistoryPrefetchPriority.ZoomOutMinimumOverview in allowed
        val progressiveAllowed = coreAllowed && HistoryPrefetchPriority.ZoomOutProgressiveCoverage in allowed

        return when (motion.state) {
            CanvasViewportMotionState.Settled -> HistoryCoverageTriggerPlan(
                updateStableAnchor = true,
                scheduleVisibleExact = visibleExactAllowed,
                scheduleCoreCoverage = coreAllowed,
                scheduleProgressiveCoverage = progressiveAllowed,
                suspendParticipantCallbacks = false,
                cacheOnlyComposition = deferCacheMisses,
            )

            CanvasViewportMotionState.SmallMove,
            CanvasViewportMotionState.MediumMove -> HistoryCoverageTriggerPlan(
                updateStableAnchor = false,
                scheduleVisibleExact = visibleExactAllowed,
                scheduleCoreCoverage = false,
                scheduleProgressiveCoverage = false,
                suspendParticipantCallbacks = false,
                cacheOnlyComposition = deferCacheMisses,
            )

            CanvasViewportMotionState.FarOrFastMove -> suspended(cacheOnly = true)
            CanvasViewportMotionState.ZoomUnsettled -> suspended(cacheOnly = true)
            CanvasViewportMotionState.RealtimeInk -> suspended(cacheOnly = true)
        }
    }

    private fun suspended(cacheOnly: Boolean) = HistoryCoverageTriggerPlan(
        updateStableAnchor = false,
        scheduleVisibleExact = false,
        scheduleCoreCoverage = false,
        scheduleProgressiveCoverage = false,
        suspendParticipantCallbacks = true,
        cacheOnlyComposition = cacheOnly,
    )
}
