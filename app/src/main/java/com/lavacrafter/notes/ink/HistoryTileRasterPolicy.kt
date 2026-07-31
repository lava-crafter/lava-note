package com.lavacrafter.notes.ink
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

/** Distinguishes viewport presentation from permission to rasterize new history tiles. */
enum class HistoryViewportInteraction {
    Settled,
    Pan,
    FastPanOrFling,
    Zoom,
}

internal data class HistoryTileRasterBudget(
    val maxTiles: Int,
    val timeBudgetNanos: Long,
    val interactive: Boolean,
) {
    val allowsRasterization: Boolean
        get() = maxTiles > 0 && timeBudgetNanos > 0L

    companion object {
        val None = HistoryTileRasterBudget(maxTiles = 0, timeBudgetNanos = 0L, interactive = false)
    }
}

/** A separate, deliberately tiny budget for the one conditional zoom-out hole repair. */
internal data class HistoryZoomGapRasterBudget(
    val maxTiles: Int,
    val timeBudgetNanos: Long,
) {
    val allowsRasterization: Boolean
        get() = maxTiles > 0 && timeBudgetNanos > 0L

    companion object {
        val None = HistoryZoomGapRasterBudget(maxTiles = 0, timeBudgetNanos = 0L)
    }
}

/** Explains a visible-tile raster admission decision in diagnostics and experiment logs. */
internal enum class HistoryTileRasterAdmissionReason {
    AllowedWithinBudget,
    CoverageCriticalPan,
    SuppressedForZoom,
    DeferredByEstimatedCost,
    TileBudgetExhausted,
    ReusableCoverageAvailable,
    NotPriorityCandidate,
}

/** Central raster permission and per-frame budget policy for history tiles. */
internal object HistoryTileRasterPolicy {
    private const val NANOS_PER_MILLISECOND = 1_000_000L
    private const val ZOOM_GAP_RASTER_BUDGET_NANOS = 1L * NANOS_PER_MILLISECOND

    fun resolve(state: InkHistoryRenderState): HistoryTileRasterBudget {
        if (state.deferCacheMisses || state.shouldSuppressNewHistoryTileRenders()) {
            return HistoryTileRasterBudget.None
        }
        return when (state.viewportInteraction) {
            HistoryViewportInteraction.Zoom -> HistoryTileRasterBudget.None
            HistoryViewportInteraction.FastPanOrFling -> {
                if (state.allowInteractiveTileMissRenders) {
                    HistoryTileRasterBudget(
                        maxTiles = 1,
                        timeBudgetNanos = 1L * NANOS_PER_MILLISECOND,
                        interactive = true,
                    )
                } else {
                    HistoryTileRasterBudget.None
                }
            }
            HistoryViewportInteraction.Pan -> {
                if (state.allowInteractiveTileMissRenders) {
                    HistoryTileRasterBudget(
                        maxTiles = 2,
                        timeBudgetNanos = 2_500_000L,
                        interactive = true,
                    )
                } else {
                    HistoryTileRasterBudget.None
                }
            }
            HistoryViewportInteraction.Settled -> HistoryTileRasterBudget(
                maxTiles = if (state.immediateViewportCatchUp) 6 else 4,
                timeBudgetNanos = if (state.immediateViewportCatchUp) {
                    5L * NANOS_PER_MILLISECOND
                } else {
                    4L * NANOS_PER_MILLISECOND
                },
                interactive = false,
            )
        }
    }

    fun resolveZoomGap(state: InkHistoryRenderState): HistoryZoomGapRasterBudget {
        if (state.deferCacheMisses || !HistoryZoomGapPolicy.isZoomOutGap(state)) {
            return HistoryZoomGapRasterBudget.None
        }
        return HistoryZoomGapRasterBudget(
            maxTiles = 1,
            timeBudgetNanos = ZOOM_GAP_RASTER_BUDGET_NANOS,
        )
    }
}
