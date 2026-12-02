// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.render

import android.util.Log
import android.os.Looper
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.canvas.scene.CanvasSceneLayerKind
import com.lavacrafter.notes.canvas.scene.CanvasSceneSnapshot
import com.lavacrafter.notes.ink.RenderMemoryCoordinator

/** Per-canvas-session event control plane; resource-specific request models never enter this type. */
internal class CanvasRenderCoordinator(
    private val postToUi: (Runnable) -> Unit,
    postToFrame: (Runnable) -> Unit,
    postFrameInvalidate: (Set<CanvasRenderResourceKind>) -> Unit,
    private val onMotionResolved: (CanvasViewportMotionSnapshot) -> Unit = {},
    // Measurement only: a resource completion dropped because its identity no longer matches the scene and anchor.
    private val onStaleReady: (CanvasRenderIdentity) -> Unit = {},
    private val demandClearingTrims: () -> Long = RenderMemoryCoordinator::demandClearingTrimCount,
) {
    private val motionTracker = CanvasViewportMotionTracker()
    private val participants = linkedMapOf<CanvasRenderResourceKind, CanvasRenderParticipant>()
    private val pendingEvents = mutableListOf<CanvasRenderEvent>()
    private val invalidationBatcher = CanvasRenderInvalidationBatcher(postToFrame, postFrameInvalidate)
    private var latestScene: CanvasSceneSnapshot? = null
    private var latestMotion: CanvasViewportMotionSnapshot? = null
    private var planPosted = false
    private var planCallbackGeneration = 0L
    private var detached = false
    private var planEpoch = 0L
    private var runtimeState = CanvasRuntimeState.VisibleFocused
    private var lastDiagnosticSignature: String? = null
    // Inputs of the last plan cycle. An unrelated recomposition re-runs the host update with the same scene and
    // stopped motion; planning it again only republishes the same demands as new revisions (Phase 7 §17.14).
    private var plannedScene: CanvasSceneSnapshot? = null
    private var plannedMotion: CanvasViewportMotionSnapshot? = null
    private var plannedDemandClearingTrims = 0L

    fun register(participant: CanvasRenderParticipant) {
        check(!detached) { "Cannot register a participant after coordinator detach" }
        participants[participant.resourceKind] = participant
    }

    fun unregister(kind: CanvasRenderResourceKind) {
        participants.remove(kind)?.onDetached()
    }

    /** [coalesceUnchanged]: the caller's View inputs did not change, so a viewport event equal to the last plan is dropped. */
    fun dispatch(
        event: CanvasRenderEvent,
        motionInput: CanvasViewportMotionInput? = null,
        immediate: Boolean = false,
        coalesceUnchanged: Boolean = false,
    ) {
        // PDF completion/pressure callbacks can originate on Dispatchers.IO.
        // The entire control plane (not just list insertion) belongs to Main:
        // identity validation must also happen after queued viewport/detach work.
        if (Looper.myLooper() != Looper.getMainLooper()) {
            val token = com.lavacrafter.notes.performance.RenderNotificationProbe.current()
            postToUi(Runnable {
                com.lavacrafter.notes.performance.RenderNotificationProbe.trace(token) {
                    dispatch(event, motionInput, immediate, coalesceUnchanged)
                }
            })
            return
        }
        if (detached) return
        when (event) {
            is CanvasRenderEvent.ScenePublished -> latestScene = event.snapshot
            is CanvasRenderEvent.ContentInvalidated -> latestScene = event.snapshot
            is CanvasRenderEvent.ViewportChanged -> latestScene = event.snapshot
            CanvasRenderEvent.Attached -> setRuntimeState(CanvasRuntimeState.VisibleFocused)
            CanvasRenderEvent.Detached -> {
                detach()
                return
            }
            else -> Unit
        }
        if (!runtimeState.renderingActive) return
        motionInput?.let {
            latestMotion = motionTracker.resolve(it).also(onMotionResolved)
        }
        if (coalesceUnchanged && !immediate && event is CanvasRenderEvent.ViewportChanged && pendingEvents.isEmpty() &&
            event.snapshot == plannedScene && latestMotion == plannedMotion &&
            demandClearingTrims() == plannedDemandClearingTrims
        ) return
        if (event is CanvasRenderEvent.ResourceReady && !isCurrentIdentity(event.identity)) {
            logDiagnostic("stale-ready:${event.identity.resourceKind}:${event.identity.sceneGeneration}:${event.identity.anchorGeneration}")
            onStaleReady(event.identity)
            return
        }
        pendingEvents += event
        if (immediate) {
            // Terminal facts cannot wait behind a queued moving plan. Flush the same control
            // plane with the final sample, and invalidate its already-posted callback.
            planCallbackGeneration++
            runPlanCycle()
        } else schedulePlanCycle()
    }

    fun trimMemory(level: Int) {
        if (detached) return
        participants.values.forEach { it.trimMemory(level) }
    }

    fun setRuntimeState(state: CanvasRuntimeState) {
        if (detached || runtimeState == state) return
        val wasActive = runtimeState.renderingActive
        runtimeState = state
        val active = state.renderingActive
        if (!active) {
            pendingEvents.clear()
            invalidationBatcher.clearPending()
        }
        plannedScene = null
        plannedMotion = null
        if (wasActive != active) {
            participants.values.forEach { it.onRenderingActiveChanged(active) }
        }
    }

    fun currentAnchorGeneration(): Long = latestMotion?.anchorGeneration ?: 0L

    fun detach() {
        if (detached) return
        detached = true
        pendingEvents.clear()
        planPosted = false
        invalidationBatcher.detach()
        participants.values.forEach { it.onDetached() }
        participants.clear()
        motionTracker.reset()
        latestMotion = null
        latestScene = null
        plannedScene = null
        plannedMotion = null
    }

    private fun schedulePlanCycle() {
        if (planPosted) return
        planPosted = true
        val generation = ++planCallbackGeneration
        postToUi(Runnable {
            if (generation == planCallbackGeneration) runPlanCycle()
        })
    }

    private fun runPlanCycle() {
        planPosted = false
        if (detached) return
        val scene = latestScene ?: return
        val motion = latestMotion ?: return
        val events = pendingEvents.toList()
        pendingEvents.clear()
        if (events.isEmpty()) return
        plannedScene = scene
        plannedMotion = motion
        plannedDemandClearingTrims = demandClearingTrims()
        val context = CanvasRenderContext(
            sceneSnapshot = scene,
            motion = motion,
            stableAnchorGeneration = motion.anchorGeneration,
            renderingActive = runtimeState.renderingActive,
            planEpoch = ++planEpoch,
        )
        var update = CanvasRenderUiUpdate()
        val completions = mutableListOf<() -> CanvasRenderUiUpdate>()
        participants.values.toList().forEach { participant ->
            val participantEvents = events.filter { event ->
                event !is CanvasRenderEvent.ResourceReady || event.identity.resourceKind == participant.resourceKind
            }
            if (participantEvents.isEmpty()) return@forEach
            val participantUpdate = participant.onRenderEvent(context, CanvasRenderEvent.Batch(participantEvents))
            completions += participantUpdate.afterDemandPublication
            update = CanvasRenderUiUpdate(
                requestPlanCycle = update.requestPlanCycle || participantUpdate.requestPlanCycle,
                invalidateResources = update.invalidateResources + participantUpdate.invalidateResources,
            )
        }
        completions.forEach { complete ->
            val completionUpdate = complete()
            update = CanvasRenderUiUpdate(
                requestPlanCycle = update.requestPlanCycle || completionUpdate.requestPlanCycle,
                invalidateResources = update.invalidateResources + completionUpdate.invalidateResources,
            )
        }
        invalidationBatcher.request(update.invalidateResources)
        if (BuildConfig.DEBUG) {
            val cycleSummary = "anchor=${context.stableAnchorGeneration} motion=${context.motion.state} " +
                "source=${context.motion.source} phase=${context.motion.phase} target=${context.motion.rasterTargetScale} " +
                "events=${events.map { it::class.simpleName }} participants=${participants.keys} " +
                "invalidate=${update.invalidateResources}"
            logDiagnostic(
                signature = cycleSummary,
                message = "cycle=${context.planEpoch} $cycleSummary",
            )
        }
        if (update.requestPlanCycle && !detached) schedulePlanCycle()
    }

    private fun isCurrentIdentity(identity: CanvasRenderIdentity): Boolean {
        val scene = latestScene ?: return false
        if (identity.noteId != scene.noteId || identity.branchId != scene.branchId ||
            identity.sceneGeneration != scene.generation.value ||
            identity.anchorGeneration != latestMotion?.anchorGeneration
        ) return false
        val layerKind = when (identity.resourceKind) {
            CanvasRenderResourceKind.InkHistory -> CanvasSceneLayerKind.InkHistory
            CanvasRenderResourceKind.Pdf -> CanvasSceneLayerKind.Pdf
            CanvasRenderResourceKind.Image -> CanvasSceneLayerKind.Image
        }
        return scene.layers.any { layer ->
            layer.kind == layerKind && layer.stableResourceId == identity.stableResourceId &&
                layer.revision == identity.resourceRevision
        }
    }

    private fun logDiagnostic(signature: String, message: String = signature) {
        if (!BuildConfig.DEBUG || signature == lastDiagnosticSignature) return
        lastDiagnosticSignature = signature
        Log.d("CanvasRenderCoordinator", message)
    }
}
