package com.lavacrafter.notes.ink.history

import com.lavacrafter.notes.ink.HistoryViewportInteraction

internal object HistoryScaleBucketPolicy {
    private const val MAX_LINEAR_OVERSAMPLING = 1.25f

    val DEFAULT_BUCKETS: List<HistoryScaleBucketId> = listOf(
        750, 900, 1_000, 1_250, 1_562, 1_952, 2_440, 3_050, 3_810, 4_760, 5_950, 6_750,
        8_437, 10_000,
    ).map(::HistoryScaleBucketId)

    fun select(requiredScale: Float): HistoryScaleBucketId {
        val safeScale = requiredScale.takeIf { it.isFinite() && it > 0f } ?: 1f
        return DEFAULT_BUCKETS.firstOrNull { it.rasterScale >= safeScale } ?: DEFAULT_BUCKETS.last()
    }

    fun validate(): Boolean = DEFAULT_BUCKETS.zipWithNext().all { (lower, upper) ->
        lower < upper && upper.rasterScale / lower.rasterScale <= MAX_LINEAR_OVERSAMPLING
    }
}

internal enum class HistoryMotionState {
    SETTLED,
    PAN,
    FAST_MOVE,
    ZOOM_UNSETTLED,
    REALTIME_INK,
}

internal data class HistoryMotionPlan(
    val enqueueVisibleHigh: Boolean,
    val includeHighGuard: Boolean,
    val includeAdjacentBase: Boolean,
    val holdStableHighBucket: Boolean,
)

internal object HistoryMotionPolicy {
    fun stateFor(
        interaction: HistoryViewportInteraction,
        realtimeInk: Boolean,
    ): HistoryMotionState = when {
        realtimeInk -> HistoryMotionState.REALTIME_INK
        interaction == HistoryViewportInteraction.Zoom -> HistoryMotionState.ZOOM_UNSETTLED
        interaction == HistoryViewportInteraction.FastPanOrFling -> HistoryMotionState.FAST_MOVE
        interaction == HistoryViewportInteraction.Pan -> HistoryMotionState.PAN
        else -> HistoryMotionState.SETTLED
    }

    fun planFor(state: HistoryMotionState): HistoryMotionPlan = when (state) {
        HistoryMotionState.SETTLED -> HistoryMotionPlan(true, true, true, false)
        // Like PDF small/medium motion, ordinary pan keeps visible HIGH demand live. The settled
        // one-ring normally covers short moves; newly exposed tiles during longer local moves are
        // still promoted without waiting for the pointer to stop.
        HistoryMotionState.PAN -> HistoryMotionPlan(true, false, false, true)
        HistoryMotionState.FAST_MOVE,
        HistoryMotionState.ZOOM_UNSETTLED,
        HistoryMotionState.REALTIME_INK,
        -> HistoryMotionPlan(false, false, false, true)
    }
}

internal class HistoryStableScaleBucket {
    private var stableBucket: HistoryScaleBucketId? = null

    fun select(requiredScale: Float, holdStable: Boolean): HistoryScaleBucketId {
        if (holdStable) return stableBucket ?: HistoryScaleBucketPolicy.select(requiredScale).also { stableBucket = it }
        return HistoryScaleBucketPolicy.select(requiredScale).also { stableBucket = it }
    }

    fun current(requiredScale: Float): HistoryScaleBucketId = stableBucket ?: HistoryScaleBucketPolicy.select(requiredScale)

    fun reset() {
        stableBucket = null
    }
}
