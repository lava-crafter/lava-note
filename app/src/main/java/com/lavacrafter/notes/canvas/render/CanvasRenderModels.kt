// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.render

import android.graphics.RectF
import com.lavacrafter.notes.canvas.scene.CanvasSceneSnapshot

internal enum class CanvasRenderResourceKind {
    InkHistory,
    Pdf,
    Image,
}

/** Runtime policy shared by workspace panes and the render control plane. */
internal enum class CanvasRuntimeState(val renderingActive: Boolean) {
    VisibleFocused(renderingActive = true),
    VisibleUnfocused(renderingActive = true),
    Suspended(renderingActive = false),
    ;

    companion object {
        fun resolve(visible: Boolean, focused: Boolean): CanvasRuntimeState = when {
            !visible -> Suspended
            focused -> VisibleFocused
            else -> VisibleUnfocused
        }
    }
}

internal enum class CanvasViewportMotionState {
    Settled,
    SmallMove,
    MediumMove,
    FarOrFastMove,
    ZoomUnsettled,
    RealtimeInk,
}

/** Set by admitted input / animation ownership, never inferred from raw pointer DOWN. */
internal enum class CanvasMotionSource { None, ManualPan, Fling, Scrollbar, ProgrammaticNavigation }
internal enum class CanvasMotionPhase { Idle, Contact, Fling, Pinch, Rebound, Programmatic }
internal enum class CanvasMotionQuality { High, NearHigh, LatestScrollbarViewport }

/** Registered before candidate measurement; distances are document viewport screenfuls. */
internal object CanvasMotionContract {
    const val VERSION = "document-motion-v1"
    const val WINDOW_MS = 80L
    const val LOW_SPEED = 0.8f
    const val FAST_SPEED = 3f
    const val EXTREME_SCROLLBAR_SPEED = 12f
    const val NEAR_DISTANCE = 0.45f
    const val FAR_DISTANCE = 3f
    const val NEAR_HIGH_TARGET = 0.95f
}

internal data class CanvasViewportMotionInput(
    val viewportRect: RectF?,
    val stableScale: Float,
    val liveScale: Float,
    val isMoving: Boolean,
    val isFastScrolling: Boolean,
    val zoomUnsettled: Boolean,
    val realtimeInk: Boolean,
    val documentVelocityX: Float = 0f,
    val documentVelocityY: Float = 0f,
    val source: CanvasMotionSource = CanvasMotionSource.None,
    val phase: CanvasMotionPhase = CanvasMotionPhase.Idle,
    val operationGeneration: Long = 0L,
)

internal data class CanvasViewportMotionSnapshot(
    val state: CanvasViewportMotionState,
    val stableViewportRect: RectF?,
    val currentViewportRect: RectF?,
    val stableScale: Float,
    val liveScale: Float,
    val screenfulDistance: Float,
    val documentVelocityX: Float,
    val documentVelocityY: Float,
    val anchorGeneration: Long,
    // The stable scale belongs to historical handoff/coverage, not current raster demand.
    val rasterTargetScale: Float = liveScale,
    val quality: CanvasMotionQuality = CanvasMotionQuality.High,
    val source: CanvasMotionSource = CanvasMotionSource.None,
    val phase: CanvasMotionPhase = CanvasMotionPhase.Idle,
    val speedScreenfulsPerSecond: Float = 0f,
    val cumulativeScreenfulDistance: Float = 0f,
    val directionX: Float = 0f,
    val directionY: Float = 0f,
    val directionReversals: Int = 0,
    val operationGeneration: Long = 0L,
)

internal enum class CanvasRenderWorkClass {
    VisibleFallback,
    VisibleExact,
    GestureGuard,
    MotionRefinement,
    NearbyPrefetch,
    Speculative,
}

internal data class CanvasRenderIdentity(
    val noteId: Long,
    val branchId: String,
    val sceneGeneration: Long,
    val anchorGeneration: Long,
    val resourceKind: CanvasRenderResourceKind,
    val stableResourceId: String,
    val resourceRevision: Long,
)

internal sealed interface CanvasRenderEvent {
    data class ScenePublished(val snapshot: CanvasSceneSnapshot) : CanvasRenderEvent
    /** A View-local render input changed even when the persisted scene revision did not. */
    data class ContentInvalidated(val snapshot: CanvasSceneSnapshot) : CanvasRenderEvent
    data class ViewportChanged(val snapshot: CanvasSceneSnapshot) : CanvasRenderEvent
    data object InteractionStarted : CanvasRenderEvent
    data object InteractionEnded : CanvasRenderEvent
    data object RealtimeInkStarted : CanvasRenderEvent
    data object RealtimeInkEnded : CanvasRenderEvent
    data class ResourceReady(
        val identity: CanvasRenderIdentity,
        val workClass: CanvasRenderWorkClass,
    ) : CanvasRenderEvent
    data class MemoryPressure(val level: Int) : CanvasRenderEvent
    data object Attached : CanvasRenderEvent
    data object Detached : CanvasRenderEvent

    /** Internal delivery form: one participant invocation represents one coalesced UI-loop cycle. */
    data class Batch(val events: List<CanvasRenderEvent>) : CanvasRenderEvent
}

internal data class CanvasRenderUiUpdate(
    val requestPlanCycle: Boolean = false,
    val invalidateResources: Set<CanvasRenderResourceKind> = emptySet(),
    // Synchronous second phase: all resource demands are published first, then safe draw
    // preparation finishes before any invalidation or return to the UI event loop.
    val afterDemandPublication: List<() -> CanvasRenderUiUpdate> = emptyList(),
)

internal data class CanvasRenderContext(
    val sceneSnapshot: CanvasSceneSnapshot,
    val motion: CanvasViewportMotionSnapshot,
    val stableAnchorGeneration: Long,
    val renderingActive: Boolean,
    val planEpoch: Long,
)
