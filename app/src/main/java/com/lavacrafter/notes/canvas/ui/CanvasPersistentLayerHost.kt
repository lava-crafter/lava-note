// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.widget.FrameLayout
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.HistoryCanvasView
import com.lavacrafter.notes.canvas.scene.CanvasDocumentContentView
import com.lavacrafter.notes.canvas.scene.CanvasSceneSnapshot
import com.lavacrafter.notes.canvas.render.CanvasRenderContext
import com.lavacrafter.notes.canvas.render.CanvasRenderCoordinator
import com.lavacrafter.notes.canvas.render.CanvasRenderEvent
import com.lavacrafter.notes.canvas.render.CanvasRenderIdentity
import com.lavacrafter.notes.canvas.render.CanvasRenderParticipant
import com.lavacrafter.notes.canvas.render.CanvasRenderResourceKind
import com.lavacrafter.notes.canvas.render.CanvasRenderUiUpdate
import com.lavacrafter.notes.canvas.render.CanvasRenderWorkClass
import com.lavacrafter.notes.canvas.render.CanvasRuntimeState
import com.lavacrafter.notes.canvas.render.CanvasViewportMotionInput
import com.lavacrafter.notes.canvas.render.CanvasMotionSource
import com.lavacrafter.notes.canvas.render.CanvasMotionPhase
import com.lavacrafter.notes.canvas.render.HistoryRenderParticipant
import com.lavacrafter.notes.canvas.render.ImageRenderParticipant
import com.lavacrafter.notes.canvas.render.ImageRenderPlanner
import com.lavacrafter.notes.canvas.render.PdfRenderParticipant
import com.lavacrafter.notes.canvas.scene.CanvasSceneLayerKind
import com.lavacrafter.notes.ink.ImageObjectRenderer
import com.lavacrafter.notes.ink.InkBackendFactory
import com.lavacrafter.notes.ink.RenderMemoryCoordinator
import com.lavacrafter.notes.ink.image.ImageRenderCoordinator
import com.lavacrafter.notes.ink.image.ImageResourceReady
import com.lavacrafter.notes.ink.pdf.PdfSnapshotUiUpdate
import com.lavacrafter.notes.ink.pdf.PdfSnapshotUiUpdatePolicy
import com.lavacrafter.notes.ink.HistorySnapshotUiUpdate
import com.lavacrafter.notes.ink.HistorySnapshotUiUpdatePolicy
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.performance.CanvasPerformanceMetrics
import com.lavacrafter.notes.performance.CanvasMeasurementIdentity
import com.lavacrafter.notes.performance.DeferredLayerList
import com.lavacrafter.notes.performance.DeferredLayerQuality
import com.lavacrafter.notes.performance.LayerQuality
import com.lavacrafter.notes.performance.PaneQualityFrame
import com.lavacrafter.notes.performance.QualityRect

/**
 * Owns the physical order of persistent document surfaces. All three children are dispatched by
 * one AndroidView host, while resource-specific backends retain their independent caches.
 */
internal class CanvasPersistentLayerHost(
    context: Context,
    historyViewFactory: (Context) -> HistoryCanvasView = { HistoryCanvasView(it) },
) : FrameLayout(context) {
    companion object {
        // UI-thread registry. Reused RenderNodes are revalidated at this traversal, never blindly
        // copied from a latest per-page gauge. A changed child stamp produces unknown coverage.
        private val measuredHosts = linkedSetOf<CanvasPersistentLayerHost>()
        private class RootMeasurement(val observer: android.view.ViewTreeObserver,
            val listener: android.view.ViewTreeObserver.OnDrawListener,
            val preDrawListener: android.view.ViewTreeObserver.OnPreDrawListener, var hosts: Int = 1) {
            val commits = com.lavacrafter.notes.performance.CanvasFrameCommitBinding()
        }
        private val measuredRoots = java.util.WeakHashMap<View, RootMeasurement>()

        private fun measuredTraversal(root: View) =
            measuredHosts.any { it.rootView === root && it.runtimeState.renderingActive }

        /**
         * `performDraw` captures commit callbacks before `draw()` dispatches
         * `OnDrawListener`, so the callback is registered here, before `performDraw`, and the draw binds its token.
         */
        private fun armFrameCommit(root: View) {
            val commits = measuredRoots[root]?.commits ?: return
            commits.clear()
            val recorder = CanvasPerformanceMetrics.measurement ?: return
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !root.isHardwareAccelerated || !measuredTraversal(root)) return
            val slot = commits.arm()
            root.viewTreeObserver.registerFrameCommitCallback {
                val committedAt = SystemClock.elapsedRealtimeNanos()
                // Recorder is synchronized and does not access Views. A second UI post
                // could let a new input supersede a frame that was already committed.
                if (slot.frameToken != 0L) recorder.frameCommitted(slot.frameToken, committedAt)
            }
        }

        private fun observeTraversal(root: View) {
            val recorder = CanvasPerformanceMetrics.measurement ?: return
            if (!measuredTraversal(root)) return
            val started = SystemClock.elapsedRealtimeNanos()
            val token = com.lavacrafter.notes.performance.CanvasMeasurementTraversal.begin(root)
            measuredRoots[root]?.commits?.bind(token)
            // Sample reused RenderNodes before this traversal, not from a posted callback that
            // may already see the next input's View state. Dirty hosts replace this sample after
            // their children actually draw below, using the same root token.
            measuredHosts.filter { it.rootView === root }.forEach { host ->
                host.measurePane(token)?.let { recorder.recordPane(token, it, SystemClock.elapsedRealtimeNanos()) }
            }
            recorder.cost(SystemClock.elapsedRealtimeNanos() - started, token, "traversal-measurement")
        }
    }
    private var measurementOwnerId: String? = null
    private var measurementPaneId: String? = null
    private var measurementKnownPages: Set<Long> = emptySet()
    private var measurementGeneration = 0L
    private var lastMeasurementIdentity: CanvasMeasurementIdentity? = null
    private var measurementStopArmed = true
    private var measurementRoot: View? = null

    internal fun configureMeasurement(ownerId: String, paneId: String, knownPages: Set<Long>) {
        if (CanvasPerformanceMetrics.measurement == null) return
        measurementOwnerId = ownerId
        measurementPaneId = paneId
        measurementKnownPages = knownPages
        backgroundView.setMeasurementOwner(ownerId)
        historyView.setMeasurementOwner(ownerId)
        if (!runtimeState.renderingActive) {
            CanvasPerformanceMetrics.measurement?.removeOwner(ownerId, "suspended")
            measuredHosts -= this
            return
        }
        if (runtimeState.renderingActive) measuredHosts += this
        measurementIdentity()?.let { CanvasPerformanceMetrics.measurement?.updateIdentity(it, "configure") }
    }

    internal fun measurementNavigationStarted() {
        if (CanvasPerformanceMetrics.measurement == null) return
        measurementStopArmed = true
        measurementViewportBinding.interactionStarted()
        measurementOwnerId?.let { CanvasPerformanceMetrics.measurement?.interactionStarted(it) }
    }

    internal fun measurementMotionState(): Map<String, Any?> = mapOf(
        "ownerId" to measurementOwnerId, "operationGeneration" to motionOperationGeneration,
        "contactActive" to admittedContactActive, "animationActive" to navigationAnimationActive,
        "realtimeInk" to historyView.isRealtimeInputActiveForCanvasRender(),
        "renderingActive" to runtimeState.renderingActive,
        "layers" to mapOf("pdf" to backgroundView.measurementMotionState(), "ink" to historyView.measurementMotionState()),
    )

    private val measurementViewportBinding = com.lavacrafter.notes.performance.CanvasMeasurementViewportBinding()

    private fun measurementIdentity(transform: CanvasViewportTransform? = null): CanvasMeasurementIdentity? {
        if (CanvasPerformanceMetrics.measurement == null) return null
        val scene = lastDispatchedScene ?: return null
        val owner = measurementOwnerId ?: return null
        val pane = measurementPaneId ?: return null
        val rect = if (transform == null) backgroundView.measurementViewport() else {
            val yEnd = transform.screenOriginDocumentY + (if (transform.invertYAxis) -1 else 1) * height / transform.safeScale.toDouble()
            QualityRect(transform.screenOriginDocumentX, minOf(transform.screenOriginDocumentY, yEnd),
                transform.screenOriginDocumentX + width / transform.safeScale.toDouble(), maxOf(transform.screenOriginDocumentY, yEnd))
        }
        if (transform != null) measurementViewportBinding.stopped(rect, transform.safeScale.toDouble())
        val (targetRect, targetScale) = if (transform != null) rect to transform.safeScale.toDouble()
            else measurementViewportBinding.resolve(rect, backgroundView.measurementLiveScale)
        val identity = CanvasMeasurementIdentity(owner, pane, scene.noteId, scene.branchId,
            historyView.measurementContentRevision, backgroundView.measurementPdfRevision,
            scene.contentRevision.layout, measurementGeneration, targetRect,
            targetScale,
            backgroundView.measurementDemandRevision, historyView.measurementDemandRevision)
        val previous = lastMeasurementIdentity
        if (previous != null && !previous.sameViewAndContent(identity.copy(viewportGeneration = previous.viewportGeneration))) measurementGeneration++
        return identity.copy(viewportGeneration = measurementGeneration).also { lastMeasurementIdentity = it }
    }

    private fun measurePane(frameToken: Long): PaneQualityFrame? {
        if (!runtimeState.renderingActive || !isShown || !isAttachedToWindow) return null
        val identity = measurementIdentity() ?: return null
        val pdfFailure = backgroundView.measurementDisplayFailure(frameToken)
            ?: "layer-viewport-mismatch".takeIf { backgroundView.measurementViewport() != identity.viewport }
        val pdf = backgroundView.measuredDisplayQuality(frameToken)?.takeIf { pdfFailure == null }
            ?: DeferredLayerQuality.done(LayerQuality("pdf", "unknown", "unknown", contentValid = false, unknownReason = pdfFailure,
                unknownDetail = backgroundView.measurementStampDetail(frameToken).takeIf { pdfFailure?.startsWith("display-stamp-") == true }))
        val scene = lastDispatchedScene
        val visibleIds = scene?.pageLayout?.visiblePageSpecs(RectF(identity.viewport.left.toFloat(), identity.viewport.top.toFloat(),
            identity.viewport.right.toFloat(), identity.viewport.bottom.toFloat()))?.map { it.pageId }
        val contentKnown = visibleIds != null && visibleIds.all { it in measurementKnownPages }
        val inkFailure = if (!contentKnown) "visible-content-not-materialized" else historyView.measurementDisplayFailure(frameToken)
            ?: "layer-viewport-mismatch".takeIf { historyView.measurementViewport() != identity.viewport }
            ?: "layer-scale-mismatch".takeIf { historyView.measurementLiveScale != identity.liveScale }
        val ink = historyView.measuredDisplayQuality(frameToken)?.takeIf { inkFailure == null }
            ?: DeferredLayerQuality.done(LayerQuality("ink", "unknown", "unknown", contentValid = false, unknownReason = inkFailure,
                unknownDetail = historyView.measurementStampDetail(frameToken).takeIf { inkFailure?.startsWith("display-stamp-") == true }))
        CanvasPerformanceMetrics.measurement?.updateIdentity(identity, "draw")
        // The layers resolve when the recorder first reads them, normally at this frame's commit.
        return PaneQualityFrame(identity, DeferredLayerList(listOf(pdf, ink)))
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        recordDrawnPane(com.lavacrafter.notes.performance.CanvasMeasurementTraversal.current(rootView))
    }

    private var lastChildDrawToken = 0L
    private var lastChildDrawEndedAtNanos = 0L

    /**
     * [childDrawEndedAtNanos] is set when a child view reports its own draw: the traversal's draw stamp is then the
     * last child's end of recording, taken before that child's Profile-only quality bookkeeping. Without it (this
     * host's own dispatchDraw) the stamp is the last child's, or now when no child drew this traversal.
     */
    private fun recordDrawnPane(token: Long, childDrawEndedAtNanos: Long? = null) {
        val recorder = CanvasPerformanceMetrics.measurement ?: return
        if (token == 0L) return
        val started = SystemClock.elapsedRealtimeNanos()
        if (childDrawEndedAtNanos != null) {
            lastChildDrawEndedAtNanos = if (lastChildDrawToken == token) maxOf(lastChildDrawEndedAtNanos, childDrawEndedAtNanos)
                else childDrawEndedAtNanos
            lastChildDrawToken = token
        }
        val drawnAt = if (lastChildDrawToken == token) lastChildDrawEndedAtNanos else started
        // This frame's vsync on the recorder clock: drawingTime is the
        // Choreographer frame time in uptime milliseconds while the tree draws, so it is up to 1ms early.
        val vsyncAt = started - (System.nanoTime() - drawingTime * 1_000_000L) // uptime is CLOCK_MONOTONIC too
        measurePane(token)?.let { recorder.recordPane(token, it, drawnAt, vsyncAt) }
        recorder.cost(SystemClock.elapsedRealtimeNanos() - started, token, "traversal-measurement")
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (CanvasPerformanceMetrics.measurement == null) return
        val root = rootView
        measurementRoot = root
        val old = measuredRoots[root]
        if (old != null) old.hosts++ else {
            val listener = android.view.ViewTreeObserver.OnDrawListener { observeTraversal(root) }
            val preDrawListener = android.view.ViewTreeObserver.OnPreDrawListener { armFrameCommit(root); true }
            measuredRoots[root] = RootMeasurement(root.viewTreeObserver, listener, preDrawListener)
            root.viewTreeObserver.addOnPreDrawListener(preDrawListener)
            root.viewTreeObserver.addOnDrawListener(listener)
        }
    }

    private fun measuredDemandPublished(layer: String, revision: Long, publishedAtNanos: Long) {
        val identity = measurementIdentity() ?: return
        if (revision != (if (layer == "pdf") identity.pdfDemandRevision else identity.inkDemandRevision)) return
        val final = lastMotionInput?.let { !it.isMoving && !it.isFastScrolling && !it.zoomUnsettled && !it.realtimeInk } == true
        CanvasPerformanceMetrics.measurement?.demandPublished(identity, layer, final, publishedAtNanos)
    }
    val backgroundView = HistoryCanvasView(
        context = context,
        historyRenderer = InkBackendFactory.createBackgroundOnlyHistoryRenderer(),
    ).apply {
        setBackgroundColor(Color.rgb(232, 232, 234))
        configurePassiveLayer()
    }

    private val imageCacheBytes = RenderMemoryCoordinator.resolveBudget(context).totalBytes.toLong()
    private val imageRenderCoordinator = ImageRenderCoordinator.create(
        context = context,
        onResourceReady = ::enqueueImageResourceReady,
    )
    private val imageRenderer = ImageObjectRenderer(imageCacheBytes) { sourceKey, targetBucket ->
        imageRenderCoordinator.acquireBestCachedBitmap(sourceKey, targetBucket)
    }

    val contentView = CanvasDocumentContentView(context).apply {
        setImageRenderer(imageRenderer)
        setImageCoordinatorSnapshotProvider(imageRenderCoordinator::snapshot)
    }

    val historyView = historyViewFactory(context).apply {
        setBackgroundColor(Color.TRANSPARENT)
        configurePassiveLayer()
    }

    private var lastDispatchedScene: CanvasSceneSnapshot? = null
    private var lastDispatchedInteracting: Boolean? = null
    private var lastVisiblePdfPages: List<Int> = emptyList()
    private var lastMotionInput: CanvasViewportMotionInput? = null
    private var lastStoppedMotionSignature: StoppedMotionSignature? = null
    private var lastStoppedViewport: CanvasLiveViewport? = null
    internal var motionOperationGeneration = 0L
        private set
    private var motionSource = CanvasMotionSource.None
    private var motionPhase = CanvasMotionPhase.Idle
    private var admittedContactActive = false
    private var navigationAnimationActive = false

    internal fun dispatchNavigationStarted(source: CanvasMotionSource, phase: CanvasMotionPhase, contact: Boolean = false) {
        motionOperationGeneration++
        motionSource = source
        motionPhase = phase
        admittedContactActive = contact
        navigationAnimationActive = !contact && phase != CanvasMotionPhase.Idle
        lastStoppedMotionSignature = null
        measurementNavigationStarted()
        lastDispatchedScene ?: return
        val input = lastMotionInput?.copy(isMoving = true, source = source, phase = phase,
            operationGeneration = motionOperationGeneration) ?: return
        lastMotionInput = input
        renderCoordinator.dispatch(CanvasRenderEvent.InteractionStarted, input)
    }

    internal fun dispatchNavigationContactEnded() {
        admittedContactActive = false
        if (!navigationAnimationActive) motionPhase = CanvasMotionPhase.Idle
    }

    internal fun dispatchNavigationAnimationEnded() {
        navigationAnimationActive = false
        if (!admittedContactActive) motionPhase = CanvasMotionPhase.Idle
    }
    private var latestImagePlanStamp: ImagePlanStamp? = null
    private var runtimeState = CanvasRuntimeState.VisibleFocused
    private val pdfUpdateLock = Any()
    private var pendingPdfUpdate = PdfSnapshotUiUpdatePolicy.NONE
    private val pendingPdfNotifications = linkedSetOf<com.lavacrafter.notes.performance.RenderNotificationToken>()
    private val historyUpdateLock = Any()
    private var pendingHistoryUpdate = HistorySnapshotUiUpdatePolicy.NONE
    private val pendingHistoryNotifications = linkedSetOf<com.lavacrafter.notes.performance.RenderNotificationToken>()
    private val historyParticipant: CanvasRenderParticipant = HistoryRenderParticipant(
        onEvent = ::applyHistoryRenderContext,
        onCoveragePlanRequested = historyView::requestHistoryCoveragePlanFromCoordinator,
        onTrimMemory = historyView::trimMemory,
    )
    private val pdfParticipant: CanvasRenderParticipant = PdfRenderParticipant(
        onEvent = ::applyPdfRenderContext,
        onTrimMemory = backgroundView::trimMemory,
        onInactiveCallback = ::suspendPdfParticipant,
    )
    private val imageParticipant: CanvasRenderParticipant = ImageRenderParticipant(
        planner = ImageRenderPlanner(imageCacheBytes) { speculativeRenderWorkAllowed() },
        coordinator = imageRenderCoordinator,
        onDemandPlanned = { context, demand ->
            latestImagePlanStamp = ImagePlanStamp(
                noteId = context.sceneSnapshot.noteId,
                branchId = context.sceneSnapshot.branchId,
                sceneGeneration = context.sceneSnapshot.generation.value,
                anchorGeneration = context.motion.anchorGeneration,
                demandRevision = demand.revision,
            )
            contentView.setImageRenderPlan(
                motionState = context.motion.state.name,
                anchorGeneration = context.motion.anchorGeneration,
                demandRevision = demand.revision,
            )
        },
    )

    private fun speculativeRenderWorkAllowed(): Boolean {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (powerManager?.isPowerSaveMode == true) return false
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            (powerManager?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE) < PowerManager.THERMAL_STATUS_MODERATE
    }
    internal val renderCoordinator = CanvasRenderCoordinator(
        postToUi = ::post,
        postToFrame = ::postOnAnimation,
        postFrameInvalidate = ::invalidatePersistentLayers,
        onMotionResolved = { motion ->
            // Input binding intentionally clears the old scene's motion. Install the newly
            // resolved common sample atomically before the deferred resource planning cycle.
            backgroundView.applyCanvasRenderMotion(motion)
            historyView.applyCanvasRenderMotion(motion)
        },
        onStaleReady = { identity ->
            if (identity.resourceKind == CanvasRenderResourceKind.InkHistory) measuredInkUiDrop("ui-stale-ready", null)
        },
    )

    init {
        CanvasPerformanceMetrics.recordPersistentLayerHostCreation()
        clipChildren = true
        clipToPadding = true
        addFullSize(backgroundView)
        addFullSize(contentView)
        addFullSize(historyView)
        backgroundView.traceRole = "pdf"
        historyView.traceRole = "ink"
        backgroundView.requireCanvasRenderMotion()
        historyView.requireCanvasRenderMotion()
        backgroundView.onCoordinatedPdfViewportTrigger = ::requestCoordinatedPdfViewportPlan
        historyView.onCoordinatedPdfViewportTrigger = ::requestCoordinatedPdfViewportPlan
        historyView.onRealtimeInputActivity = ::dispatchRealtimeInkMotion
        historyView.onRealtimeInputSettled = ::dispatchRealtimeInkSettledMotion
        backgroundView.onPdfSnapshotUiUpdate = ::enqueuePdfSnapshotUiUpdate
        historyView.onHistorySnapshotUiUpdate = ::enqueueHistorySnapshotUiUpdate
        backgroundView.onMeasurementDemandPublished = ::measuredDemandPublished
        historyView.onMeasurementDemandPublished = ::measuredDemandPublished
        historyView.onMeasurementHistoryUiRejected = { reason -> measuredInkUiDrop("ui-rejected", reason) }
        // Android may refresh a dirty child's RenderNode without re-recording this FrameLayout's
        // dispatchDraw. The last child draw replaces the pre-traversal reused-node sample too.
        backgroundView.onMeasurementDrawn = { token, endedAt -> recordDrawnPane(token, endedAt) }
        contentView.onMeasurementDrawn = { token, endedAt -> recordDrawnPane(token, endedAt) }
        historyView.onMeasurementDrawn = { token, endedAt -> recordDrawnPane(token, endedAt) }
        renderCoordinator.register(historyParticipant)
        renderCoordinator.register(pdfParticipant)
        renderCoordinator.register(imageParticipant)
        RenderMemoryCoordinator.registerImageRenderCoordinator(imageRenderCoordinator)
    }

    /** Supplies both persistent renderers with one common viewport-motion snapshot per session. */
    fun dispatchRenderState(
        snapshot: CanvasSceneSnapshot,
        liveViewport: CanvasLiveViewport,
        isTransforming: Boolean,
        zoomUnsettled: Boolean,
        runtimeState: CanvasRuntimeState,
        renderInputsChanged: Boolean = true,
    ) {
        this.runtimeState = runtimeState
        if (!runtimeState.renderingActive) {
            measurementViewportBinding.interactionStarted()
            discardMeasuredNotifications()
            measurementOwnerId?.let { CanvasPerformanceMetrics.measurement?.removeOwner(it, "suspended") }
            measuredHosts -= this
        } else if (measurementOwnerId != null) measuredHosts += this
        renderCoordinator.setRuntimeState(runtimeState)
        if (!runtimeState.renderingActive) {
            lastDispatchedInteracting = isTransforming
            lastVisiblePdfPages = emptyList()
            return
        }
        val event = if (lastDispatchedScene?.generation == snapshot.generation) {
            CanvasRenderEvent.ViewportChanged(snapshot)
        } else {
            CanvasRenderEvent.ScenePublished(snapshot)
        }
        val previousScene = lastDispatchedScene
        lastDispatchedScene = snapshot
        CanvasPerformanceMetrics.measurement?.takeIf { it.traceArmed }
            ?.renderDispatchTraced(measurementOwnerId, event::class.java.simpleName, snapshot.generation.value)
        val historyState = historyView.snapshotRenderState()
        val liveMotionInput = CanvasViewportMotionInput(
            viewportRect = liveViewport.documentRect,
            stableScale = snapshot.viewport.transform.safeScale,
            liveScale = liveViewport.transform.safeScale,
            isMoving = admittedContactActive || navigationAnimationActive || isTransforming || historyState?.isInteracting == true,
            isFastScrolling = historyState?.isFastScrolling == true,
            zoomUnsettled = zoomUnsettled || historyState?.pdfZoomingOutActive == true ||
                historyState?.viewportScaleUnsettled == true,
            realtimeInk = historyView.isRealtimeInputActiveForCanvasRender(),
            documentVelocityX = historyState?.viewportMotion?.velocityX ?: 0f,
            documentVelocityY = historyState?.viewportMotion?.velocityY ?: 0f,
            source = motionSource,
            phase = if (zoomUnsettled && admittedContactActive) CanvasMotionPhase.Pinch else motionPhase,
            operationGeneration = motionOperationGeneration,
        )
        // Only new ownership can supersede a terminal sample. A delayed Compose viewport can
        // differ too (notably the last spring frame); that is not a new accepted navigation.
        // Contact, animation, realtime-ink admission and a resize of this host explicitly release this latch.
        val stoppedMotion = lastMotionInput?.takeIf {
            lastStoppedMotionSignature != null &&
                !admittedContactActive &&
                !navigationAnimationActive &&
                !it.realtimeInk
        }?.let { stopped ->
            // Never freeze an old window's viewport size (a resize also releases the latch, see onSizeChanged).
            val rect = lastStoppedViewport?.transform?.let(::viewportRectFor)
            if (rect == null) stopped else stopped.copy(viewportRect = rect)
        }
        val motionInput = stoppedMotion ?: liveMotionInput
        if (stoppedMotion != null) {
            // Delayed Compose inputs may still contain the pre-pinch handoff bucket. Keep both
            // requested/applied buckets aligned with the latched physical stop, not that old input.
            val finalViewport = lastStoppedViewport ?: liveViewport
            listOf(backgroundView, historyView).forEach { view ->
                view.markViewportMotionStopped()
                view.applyStoppedViewport(finalViewport.transform, stoppedMotion.viewportRect ?: finalViewport.documentRect)
                view.markViewportMotionStopped()
            }
        }
        if (stoppedMotion == null &&
            (motionInput.isMoving || motionInput.isFastScrolling || motionInput.zoomUnsettled || motionInput.realtimeInk)
        ) {
            lastStoppedMotionSignature = null
        }
        if (CanvasPerformanceMetrics.measurement != null && previousScene == snapshot && lastMotionInput == motionInput) {
            CanvasPerformanceMetrics.measurement?.renderDispatchCounted(
                if (renderInputsChanged) "repeat-with-view-input-change" else "repeat-coalescible")
        }
        lastMotionInput = motionInput
        // New-input evidence comes from the actual admission/ink/fast-scroll callbacks. A
        // delayed Compose isTransforming flag is not a new gesture and must not invalidate a
        // stop that was already published by the production terminal callback.
        measurementIdentity()?.let { CanvasPerformanceMetrics.measurement?.updateIdentity(it, "dispatch") }
        renderCoordinator.dispatch(event = event, motionInput = motionInput, coalesceUnchanged = !renderInputsChanged)
        if (lastDispatchedInteracting == true && !isTransforming) {
            renderCoordinator.dispatch(CanvasRenderEvent.InteractionEnded, motionInput)
        }
        lastDispatchedInteracting = isTransforming
        // Scrollbar drags can republish the scene as landing pages materialize; they still navigate.
        publishPdfPlanForEnteredPages(navigating = motionInput.isMoving || motionInput.isFastScrolling)
    }

    /**
     * A PDF page draws nothing until it has a published draw plan, and the coalesced plan cycle
     * runs only after this frame draws. When navigation moves a page into an
     * already populated viewport, publish the PDF plan now; the motion sample was already applied
     * by [renderCoordinator]. Opening, restoring and programmatic jumps keep the coalesced path:
     * planning every page entry synchronously raised 3-pane PSS by 70-100 MiB.
     */
    private fun publishPdfPlanForEnteredPages(navigating: Boolean) {
        val visible = backgroundView.visiblePdfPageIndices()
        if (visible == lastVisiblePdfPages) return
        val entered = lastVisiblePdfPages.isNotEmpty() && visible.any { it !in lastVisiblePdfPages }
        lastVisiblePdfPages = visible
        if (navigating && entered) backgroundView.requestPdfViewportPlanFromCoordinator(immediate = true)
    }

    /** Releases the terminal-motion protection for a genuinely new fast-scroll thumb contact. */
    internal fun dispatchFastScrollInteractionStarted() {
        dispatchNavigationStarted(CanvasMotionSource.Scrollbar, CanvasMotionPhase.Contact, contact = true)
    }

    /** Publishes history-only mutable View inputs through the common render control plane. */
    internal fun dispatchHistoryContentInvalidated() {
        val scene = lastDispatchedScene ?: return
        val motionInput = lastMotionInput ?: return
        renderCoordinator.dispatch(CanvasRenderEvent.ContentInvalidated(scene), motionInput)
    }

    /**
     * A resize (the device turning, split screen) makes the viewport controller fit the viewport to the new
     * size, which moves its origin. A latched stop still holds the old origin: background and ink would stay
     * there while images and math, which follow the controller, move. From a resize on, the controller's
     * viewport is the one both layers show, until the next stop latches again.
     */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw > 0 && oldh > 0 && (w != oldw || h != oldh)) {
            lastStoppedMotionSignature = null
            lastStoppedViewport = null
        }
    }

    override fun onDetachedFromWindow() {
        measurementViewportBinding.interactionStarted()
        discardMeasuredNotifications()
        measurementRoot?.let { root ->
            measuredRoots[root]?.let { registration ->
                if (--registration.hosts == 0) {
                    if (registration.observer.isAlive) {
                        registration.observer.removeOnDrawListener(registration.listener)
                        registration.observer.removeOnPreDrawListener(registration.preDrawListener)
                    }
                    registration.commits.clear()
                    measuredRoots.remove(root)
                    com.lavacrafter.notes.performance.CanvasMeasurementTraversal.remove(root)
                }
            }
        }
        measurementRoot = null
        measurementOwnerId?.let { CanvasPerformanceMetrics.measurement?.removeOwner(it, "closed") }
        measuredHosts -= this
        renderCoordinator.detach()
        RenderMemoryCoordinator.unregisterImageRenderCoordinator(imageRenderCoordinator)
        lastDispatchedInteracting = null
        lastVisiblePdfPages = emptyList()
        lastMotionInput = null
        lastStoppedMotionSignature = null
        lastStoppedViewport = null
        latestImagePlanStamp = null
        super.onDetachedFromWindow()
    }

    /**
     * Publishes the viewport that is actually displayed after a fling was stopped. The caller must
     * invoke this only after the navigation/fling lifecycle has stopped; this method deliberately
     * does not infer that state from an InteractionEnded event.
     */
    internal fun dispatchFinalStoppedMotion(
        reason: String,
        viewportTransform: CanvasViewportTransform? = null,
        expectedOperationGeneration: Long = motionOperationGeneration,
    ) {
        lastDispatchedScene ?: return
        if (expectedOperationGeneration != motionOperationGeneration || admittedContactActive || navigationAnimationActive) return
        // No pdfZoomingOutActive/viewportScaleUnsettled deferral: the terminal transform is the
        // exact final scale, and a true stop publishes both layers' final demand within one frame.
        if (measurementStopArmed && reason != "history_prefetch_settled") {
            measurementIdentity(viewportTransform)?.let { identity ->
                val source = when (motionSource) {
                    CanvasMotionSource.ProgrammaticNavigation -> "programmatic-navigation"
                    CanvasMotionSource.Scrollbar -> "scrollbar"
                    CanvasMotionSource.Fling -> "fling"
                    CanvasMotionSource.ManualPan -> "touch"
                    CanvasMotionSource.None -> "production-stop"
                }
                CanvasPerformanceMetrics.measurement?.beginStop(identity, reason, source, motionOperationGeneration)
                measurementStopArmed = false
            }
        }
        motionPhase = CanvasMotionPhase.Idle
        backgroundView.markViewportMotionStopped()
        historyView.markViewportMotionStopped()
        viewportTransform?.let { transform ->
            viewportRectFor(transform)?.let { rect ->
                backgroundView.applyStoppedViewport(transform, rect)
                historyView.applyStoppedViewport(transform, rect)
                // Images/math otherwise wait for the next Compose update to see the final viewport.
                // An inactive host (hidden tab) draws nothing; the surface update re-applies all three on reactivation.
                if (runtimeState.renderingActive) {
                    contentView.setVisibleDocumentRect(rect)
                    contentView.setImageDisplayScale(transform.safeScale)
                    contentView.setViewportTransformPresentation(transform)
                }
            }
        }
        backgroundView.markViewportMotionStopped()
        historyView.markViewportMotionStopped()
        // The terminal controller transform is already the exact sample. Do not build another
        // full resource render state just to rediscover that viewport and scale.
        val finalRect = viewportTransform?.let(::viewportRectFor)
        val state = if (finalRect == null) backgroundView.snapshotRenderState() ?: historyView.snapshotRenderState() else null
        measurementOwnerId?.let { CanvasPerformanceMetrics.measurement?.stopPublicationStage(it, "inputs-applied") }
        val previous = lastMotionInput
        val viewport = finalRect ?:
            state?.viewportRect?.let(::RectF) ?: previous?.viewportRect?.let(::RectF) ?: return
        val liveScale = viewportTransform?.safeScale ?: state?.viewportTransform?.safeScale ?: previous?.liveScale ?: return
        val stableScale = liveScale
        val signature = StoppedMotionSignature(
            viewport = viewport,
            stableScale = stableScale,
            liveScale = liveScale,
        )
        if (lastStoppedMotionSignature == signature) return
        lastStoppedMotionSignature = signature
        val finalTransform = viewportTransform ?: state?.viewportTransform
        lastStoppedViewport = finalTransform?.let { CanvasLiveViewport(it, RectF(viewport)) }
        val stoppedInput = CanvasViewportMotionInput(
            viewportRect = viewport,
            stableScale = stableScale,
            liveScale = liveScale,
            isMoving = false,
            isFastScrolling = false,
            zoomUnsettled = false,
            realtimeInk = historyView.isRealtimeInputActiveForCanvasRender(),
            documentVelocityX = 0f,
            documentVelocityY = 0f,
            source = motionSource,
            phase = CanvasMotionPhase.Idle,
            operationGeneration = motionOperationGeneration,
        )
        lastMotionInput = stoppedInput
        if (BuildConfig.DEBUG) {
            Log.d(
                "CanvasRenderCoordinator",
                "viewportMotionStop reason=$reason viewport=${viewport.toDebugString()}",
            )
        }
        renderCoordinator.dispatch(CanvasRenderEvent.InteractionEnded, stoppedInput, immediate = true)
    }

    private fun viewportRectFor(transform: CanvasViewportTransform): RectF? {
        if (width <= 0 || height <= 0) return null
        val first = transform.screenToDocument(Offset.Zero)
        val last = transform.screenToDocument(Offset(width.toFloat(), height.toFloat()))
        return RectF(
            minOf(first.x, last.x),
            minOf(first.y, last.y),
            maxOf(first.x, last.x),
            maxOf(first.y, last.y),
        )
    }

    private fun requestCoordinatedPdfViewportPlan() {
        if (!runtimeState.renderingActive) return
        val scene = lastDispatchedScene ?: return
        val previousMotionInput = lastMotionInput ?: return
        // Delayed scale settling happens inside HistoryCanvasView, after Compose has supplied
        // the last render state. Reusing the previous input would keep its stale
        // `zoomUnsettled`/interaction flags and republish an indefinitely deferred PDF plan.
        // The callback is emitted by the PDF-capable background view. Its delayed stable-scale
        // update can lead the history-only view by a frame, so use it as the authoritative
        // motion sample for this PDF plan.
        val renderState = backgroundView.snapshotRenderState() ?: historyView.snapshotRenderState()
        // This callback can be emitted by an invalidate after a HIGH admission. Do not let the
        // renderer's one-frame-late interaction flags turn an already-published stop demand into
        // a new moving revision; that would make its admitted HIGH work stale before it draws.
        val motionInput = previousMotionInput.takeIf {
            lastStoppedMotionSignature != null &&
                !admittedContactActive && !navigationAnimationActive &&
                !historyView.isRealtimeInputActiveForCanvasRender()
        } ?: previousMotionInput.copy(
            viewportRect = renderState?.viewportRect?.let(::RectF) ?: previousMotionInput.viewportRect,
            stableScale = renderState?.stableRenderScale ?: previousMotionInput.stableScale,
            liveScale = renderState?.viewportTransform?.safeScale ?: previousMotionInput.liveScale,
            isMoving = renderState?.isInteracting ?: previousMotionInput.isMoving,
            isFastScrolling = renderState?.isFastScrolling ?: previousMotionInput.isFastScrolling,
            zoomUnsettled = renderState?.let {
                it.pdfZoomingOutActive || it.viewportScaleUnsettled
            } ?: previousMotionInput.zoomUnsettled,
            realtimeInk = historyView.isRealtimeInputActiveForCanvasRender(),
            documentVelocityX = renderState?.viewportMotion?.velocityX ?: previousMotionInput.documentVelocityX,
            documentVelocityY = renderState?.viewportMotion?.velocityY ?: previousMotionInput.documentVelocityY,
        )
        lastMotionInput = motionInput
        renderCoordinator.dispatch(CanvasRenderEvent.ViewportChanged(scene), motionInput)
    }

    private fun dispatchRealtimeInkMotion() {
        if (lastMotionInput?.realtimeInk != true) motionOperationGeneration++
        lastStoppedMotionSignature = null
        measurementNavigationStarted()
        val scene = lastDispatchedScene ?: return
        val motionInput = sampleCurrentMotionInput(realtimeInk = true) ?: return
        lastMotionInput = motionInput
        renderCoordinator.dispatch(CanvasRenderEvent.RealtimeInkStarted, motionInput)
    }

    private fun dispatchRealtimeInkSettledMotion() {
        lastDispatchedScene ?: return
        val motionInput = sampleCurrentMotionInput(realtimeInk = false) ?: return
        lastMotionInput = motionInput
        renderCoordinator.dispatch(CanvasRenderEvent.RealtimeInkEnded, motionInput)
    }

    private fun sampleCurrentMotionInput(realtimeInk: Boolean): CanvasViewportMotionInput? {
        val previous = lastMotionInput ?: return null
        val state = historyView.snapshotRenderState() ?: backgroundView.snapshotRenderState()
        return previous.copy(
            viewportRect = state?.viewportRect?.let(::RectF) ?: previous.viewportRect,
            stableScale = state?.stableRenderScale ?: previous.stableScale,
            liveScale = state?.viewportTransform?.safeScale ?: previous.liveScale,
            isMoving = state?.isInteracting ?: previous.isMoving,
            isFastScrolling = state?.isFastScrolling ?: previous.isFastScrolling,
            zoomUnsettled = state?.let { it.pdfZoomingOutActive || it.viewportScaleUnsettled }
                ?: previous.zoomUnsettled,
            realtimeInk = realtimeInk,
            documentVelocityX = state?.viewportMotion?.velocityX ?: previous.documentVelocityX,
            documentVelocityY = state?.viewportMotion?.velocityY ?: previous.documentVelocityY,
            operationGeneration = motionOperationGeneration,
        )
    }

    private fun applyHistoryRenderContext(
        context: CanvasRenderContext,
        event: CanvasRenderEvent,
    ): CanvasRenderUiUpdate {
        if (context.motion.state == com.lavacrafter.notes.canvas.render.CanvasViewportMotionState.Settled &&
            (event as? CanvasRenderEvent.Batch)?.events?.any { it is CanvasRenderEvent.InteractionEnded } == true) {
            measurementOwnerId?.let { CanvasPerformanceMetrics.measurement?.stopPublicationStage(it, "history-start") }
        }
        historyView.applyCanvasRenderContext(context)
        val events = (event as? CanvasRenderEvent.Batch)?.events.orEmpty()
        val contentInvalidated = events.any {
            it is CanvasRenderEvent.ScenePublished || it is CanvasRenderEvent.ContentInvalidated
        }
        if (events.none { it is CanvasRenderEvent.ResourceReady }) {
            return CanvasRenderUiUpdate(
                invalidateResources = if (contentInvalidated) {
                    setOf(CanvasRenderResourceKind.InkHistory)
                } else {
                    emptySet()
                },
            )
        }
        val update = synchronized(historyUpdateLock) {
            pendingHistoryNotifications.forEach { it.record("ui-applied") }
            pendingHistoryNotifications.clear()
            pendingHistoryUpdate.also { pendingHistoryUpdate = HistorySnapshotUiUpdatePolicy.NONE }
        }
        if (!update.invalidateCanvas && !contentInvalidated) measuredInkUiDrop("ui-drained-no-invalidate", null)
        return CanvasRenderUiUpdate(
            invalidateResources = if (update.invalidateCanvas || contentInvalidated) {
                setOf(CanvasRenderResourceKind.InkHistory)
            } else {
                emptySet()
            },
        )
    }

    private fun applyPdfRenderContext(
        context: CanvasRenderContext,
        event: CanvasRenderEvent,
    ): CanvasRenderUiUpdate {
        val terminal = context.motion.state == com.lavacrafter.notes.canvas.render.CanvasViewportMotionState.Settled &&
            (event as? CanvasRenderEvent.Batch)?.events?.any { it is CanvasRenderEvent.InteractionEnded } == true
        if (terminal) measurementOwnerId?.let { CanvasPerformanceMetrics.measurement?.stopPublicationStage(it, "pdf-start") }
        backgroundView.applyCanvasRenderContext(context)
        val events = (event as? CanvasRenderEvent.Batch)?.events.orEmpty()
        if (events.any {
                it is CanvasRenderEvent.ScenePublished || it is CanvasRenderEvent.ViewportChanged ||
                    it is CanvasRenderEvent.InteractionEnded
            }) {
            backgroundView.requestPdfViewportPlanFromCoordinator(
                immediate = terminal,
            )
        }
        if (terminal) measurementOwnerId?.let { CanvasPerformanceMetrics.measurement?.stopPublicationStage(it, "pdf-end") }
        if (events.none { it is CanvasRenderEvent.ResourceReady }) return CanvasRenderUiUpdate()
        val update = synchronized(pdfUpdateLock) {
            pendingPdfNotifications.forEach { it.record("ui-applied") }
            pendingPdfNotifications.clear()
            pendingPdfUpdate.also { pendingPdfUpdate = PdfSnapshotUiUpdatePolicy.NONE }
        }
        if (update.scheduleViewportPlan) backgroundView.requestPdfViewportPlanFromCoordinator()
        return CanvasRenderUiUpdate(
            invalidateResources = if (update.invalidateCanvas) setOf(CanvasRenderResourceKind.Pdf) else emptySet(),
        )
    }

    private fun enqueuePdfSnapshotUiUpdate(update: PdfSnapshotUiUpdate) {
        if (!update.hasWork || !runtimeState.renderingActive) return
        val identity = currentPdfIdentity() ?: return
        synchronized(pdfUpdateLock) {
            pendingPdfUpdate = PdfSnapshotUiUpdate(
                // Tokens are retained separately; production update merging remains unchanged.
                scheduleViewportPlan = pendingPdfUpdate.scheduleViewportPlan || update.scheduleViewportPlan,
                invalidateCanvas = pendingPdfUpdate.invalidateCanvas || update.invalidateCanvas,
            )
            com.lavacrafter.notes.performance.RenderNotificationProbe.current()?.let {
                it.record("ui-notified")
                if (pendingPdfNotifications.size < 4096) pendingPdfNotifications.add(it)
                else CanvasPerformanceMetrics.measurement?.noteOverflow()
            }
        }
        renderCoordinator.dispatch(CanvasRenderEvent.ResourceReady(identity, CanvasRenderWorkClass.VisibleExact))
    }

    private fun suspendPdfParticipant() {
        backgroundView.clearPdfDemandForInactive()
        synchronized(pdfUpdateLock) {
            pendingPdfNotifications.forEach { it.record("ui-discarded") }
            pendingPdfNotifications.clear()
            pendingPdfUpdate = PdfSnapshotUiUpdatePolicy.NONE
        }
    }

    private fun discardMeasuredNotifications() {
        synchronized(pdfUpdateLock) {
            pendingPdfNotifications.forEach { it.record("ui-discarded") }
            pendingPdfNotifications.clear()
        }
        synchronized(historyUpdateLock) {
            pendingHistoryNotifications.forEach { it.record("ui-discarded") }
            pendingHistoryNotifications.clear()
        }
    }

    private fun measuredInkUiDrop(stage: String, reason: String?) {
        val owner = measurementOwnerId ?: return
        CanvasPerformanceMetrics.measurement?.task("ink", owner, historyView.measurementDemandRevision, 0L, stage, failureReason = reason)
    }

    private fun enqueueHistorySnapshotUiUpdate(update: HistorySnapshotUiUpdate) {
        if (!update.hasWork) return
        val identity = currentHistoryIdentity() ?: return measuredInkUiDrop("ui-no-identity", null)
        synchronized(historyUpdateLock) {
            pendingHistoryUpdate = HistorySnapshotUiUpdate(
                refreshCoverageReadiness = pendingHistoryUpdate.refreshCoverageReadiness || update.refreshCoverageReadiness,
                scheduleCoveragePlan = pendingHistoryUpdate.scheduleCoveragePlan || update.scheduleCoveragePlan,
                invalidateCanvas = pendingHistoryUpdate.invalidateCanvas || update.invalidateCanvas,
            )
            com.lavacrafter.notes.performance.RenderNotificationProbe.current()?.let {
                it.record("ui-notified")
                if (pendingHistoryNotifications.size < 4096) pendingHistoryNotifications.add(it)
                else CanvasPerformanceMetrics.measurement?.noteOverflow()
            }
        }
        renderCoordinator.dispatch(CanvasRenderEvent.ResourceReady(identity, CanvasRenderWorkClass.VisibleExact))
    }

    private fun enqueueImageResourceReady(update: ImageResourceReady) {
        post {
            val scene = lastDispatchedScene ?: return@post
            val planStamp = latestImagePlanStamp?.takeIf { it.demandRevision == update.demandRevision }
                ?: return@post
            val consumerIds = update.consumerImageIds
            scene.layers.asSequence()
                .filter { layer ->
                    layer.kind == CanvasSceneLayerKind.Image && layer.contentId?.toString() in consumerIds
                }
                .forEach { layer ->
                    val identity = CanvasRenderIdentity(
                        noteId = planStamp.noteId,
                        branchId = planStamp.branchId,
                        sceneGeneration = planStamp.sceneGeneration,
                        anchorGeneration = planStamp.anchorGeneration,
                        resourceKind = CanvasRenderResourceKind.Image,
                        stableResourceId = layer.stableResourceId,
                        resourceRevision = layer.revision,
                    )
                    renderCoordinator.dispatch(
                        CanvasRenderEvent.ResourceReady(identity, CanvasRenderWorkClass.VisibleExact),
                    )
                }
        }
    }

    private fun currentPdfIdentity(): CanvasRenderIdentity? {
        val scene = lastDispatchedScene ?: return null
        val layer = scene.layers.firstOrNull { it.kind.name == "Pdf" } ?: return null
        return CanvasRenderIdentity(
            noteId = scene.noteId,
            branchId = scene.branchId,
            sceneGeneration = scene.generation.value,
            anchorGeneration = renderCoordinator.currentAnchorGeneration(),
            resourceKind = CanvasRenderResourceKind.Pdf,
            stableResourceId = layer.stableResourceId,
            resourceRevision = layer.revision,
        )
    }

    private fun currentHistoryIdentity(): CanvasRenderIdentity? {
        val scene = lastDispatchedScene ?: return null
        val layer = scene.layers.firstOrNull { it.kind.name == "InkHistory" } ?: return null
        return CanvasRenderIdentity(
            noteId = scene.noteId,
            branchId = scene.branchId,
            sceneGeneration = scene.generation.value,
            anchorGeneration = renderCoordinator.currentAnchorGeneration(),
            resourceKind = CanvasRenderResourceKind.InkHistory,
            stableResourceId = layer.stableResourceId,
            resourceRevision = layer.revision,
        )
    }

    private fun invalidatePersistentLayers(resources: Set<CanvasRenderResourceKind>) {
        measurementOwnerId?.let { owner ->
            if (CanvasRenderResourceKind.Pdf in resources) CanvasPerformanceMetrics.measurement?.task("pdf", owner, backgroundView.measurementDemandRevision, 0L, "ui-applied")
            if (CanvasRenderResourceKind.InkHistory in resources) CanvasPerformanceMetrics.measurement?.task("ink", owner, historyView.measurementDemandRevision, 0L, "ui-applied")
        }
        // The batcher already delivers on the frame callback; invalidate for this frame's traversal
        // rather than posting another vsync.
        if (CanvasRenderResourceKind.Pdf in resources) backgroundView.invalidate()
        if (CanvasRenderResourceKind.InkHistory in resources) historyView.invalidate()
        if (CanvasRenderResourceKind.Image in resources) contentView.invalidate()
    }

    private fun addFullSize(view: View) {
        addView(
            view,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )
    }

    internal data class StoppedMotionSignature(
        val viewport: RectF,
        val stableScale: Float,
        val liveScale: Float,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is StoppedMotionSignature) return false
            return viewport.left == other.viewport.left &&
                viewport.top == other.viewport.top &&
                viewport.right == other.viewport.right &&
                viewport.bottom == other.viewport.bottom &&
                stableScale == other.stableScale &&
                liveScale == other.liveScale
        }

        override fun hashCode(): Int {
            var result = viewport.left.toBits()
            result = 31 * result + viewport.top.toBits()
            result = 31 * result + viewport.right.toBits()
            result = 31 * result + viewport.bottom.toBits()
            result = 31 * result + stableScale.toBits()
            result = 31 * result + liveScale.toBits()
            return result
        }

        fun matches(viewport: RectF, stableScale: Float, liveScale: Float): Boolean =
            this.viewport.left == viewport.left &&
                this.viewport.top == viewport.top &&
                this.viewport.right == viewport.right &&
                this.viewport.bottom == viewport.bottom &&
                this.stableScale == stableScale &&
                this.liveScale == liveScale
    }

    private data class ImagePlanStamp(
        val noteId: Long,
        val branchId: String,
        val sceneGeneration: Long,
        val anchorGeneration: Long,
        val demandRevision: Long,
    )

    private fun RectF.toDebugString(): String = "[${left.toInt()},${top.toInt()},${right.toInt()},${bottom.toInt()}]"

    private fun View.configurePassiveLayer() {
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
}
