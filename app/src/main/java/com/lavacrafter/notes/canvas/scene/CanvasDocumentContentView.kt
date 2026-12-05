// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.scene

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.data.documentBounds
import com.lavacrafter.notes.imageObjectSelectionBounds
import com.lavacrafter.notes.toRectF
import com.lavacrafter.notes.ink.ImageObjectRenderer
import com.lavacrafter.notes.ink.ImageRenderObservation
import com.lavacrafter.notes.ink.image.ImageCoordinatorSnapshot
import com.lavacrafter.notes.ink.image.ImageRenderDebugDiagnostics
import com.lavacrafter.notes.ink.image.ImageRenderDebugSnapshot
import com.lavacrafter.notes.math.MathWidgetRenderer
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.rendersContentOutsideBounds
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.performance.CanvasPerformanceMetrics

/**
 * Draws instance-level image and math content in scene order. Interaction chrome intentionally
 * remains in the overlay view above realtime ink.
 */
internal class CanvasDocumentContentView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {
    private val compositor = CanvasDocumentCompositor()
    private val mathRenderer = MathWidgetRenderer().apply { text = com.lavacrafter.notes.math.MathRenderText.of(context) }
    var preparedFunctions: com.lavacrafter.notes.math.MathPreparedFunctions? = null
        private set

    fun setPreparedFunctions(functions: com.lavacrafter.notes.math.MathPreparedFunctions, stale: Boolean, message: String) {
        // Called on every recomposition: redraw only for a change (review: drawing work on the ink path).
        if (preparedFunctions === functions && mathRenderer.functionsStale == stale && mathRenderer.functionStatusText == message) return
        preparedFunctions = functions
        mathRenderer.preparedFunctions = functions
        mathRenderer.functionsStale = stale
        mathRenderer.functionStatusText = message
        postInvalidateOnAnimation()
    }

    fun setComputedMathContent(content: Map<Long, com.lavacrafter.notes.math.MathComputedContent>) {
        if (mathRenderer.computedContent == content) return
        mathRenderer.computedContent = content.toMap()
        postInvalidateOnAnimation()
    }

    fun setMathRenderConfig(renderConfig: MathRenderConfig) {
        if (mathRenderer.renderConfig == renderConfig) return
        mathRenderer.renderConfig = renderConfig
        postInvalidateOnAnimation()
    }
    private var imageRenderer: ImageObjectRenderer? = null
    private var snapshot: CanvasSceneSnapshot? = null
    internal var visibleDocumentRect: RectF? = null
        private set
    internal var presentedViewportTransform: CanvasViewportTransform? = null
        private set
    internal var imageDisplayScale: Float? = null
        private set
    private var imageMotionState: String = "Settled"
    private var imageAnchorGeneration: Long = 0L
    private var imageDemandRevision: Long = 0L
    private var imageCoordinatorSnapshotProvider: (() -> ImageCoordinatorSnapshot)? = null

    var hiddenMathWidgetIds: Set<Long> = emptySet()
        set(value) {
            val normalized = value.toSet()
            if (field == normalized) return
            field = normalized
            postInvalidateOnAnimation()
        }

    init {
        setBackgroundColor(Color.TRANSPARENT)
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    // The viewport inputs below (scene, visible rect, display scale, presentation transform) arrive from the
    // surface layer's Compose update, which runs in the frame's animation callback before its traversal.
    // The background and history layers invalidate there for the same traversal. A posted invalidation would
    // redraw images and math one vsync after the page has moved.
    // Outside a frame, invalidate() lands on the next vsync just like a post, so this only ever draws earlier.

    fun applyScene(snapshot: CanvasSceneSnapshot): Boolean {
        if (this.snapshot === snapshot) return false
        this.snapshot = snapshot
        invalidate()
        return true
    }

    fun setImageRenderer(renderer: ImageObjectRenderer) {
        if (imageRenderer === renderer) return
        imageRenderer = renderer
        postInvalidateOnAnimation()
    }

    fun setImageDisplayScale(scale: Float) {
        val normalized = scale.coerceAtLeast(0.001f)
        if (imageDisplayScale == normalized) return
        imageDisplayScale = normalized
        invalidate()
    }

    fun setImageRenderPlan(
        motionState: String,
        anchorGeneration: Long,
        demandRevision: Long,
    ) {
        imageMotionState = motionState
        imageAnchorGeneration = anchorGeneration
        imageDemandRevision = demandRevision
    }

    fun setImageCoordinatorSnapshotProvider(provider: () -> ImageCoordinatorSnapshot) {
        imageCoordinatorSnapshotProvider = provider
    }

    /**
     * Sets the document area presently visible on this physical surface.
     *
     * The scene viewport remains intentionally frozen while a gesture is in progress, but content
     * culling must follow the presentation viewport so decoded images can appear before settle.
     */
    fun setVisibleDocumentRect(rect: RectF?) {
        if (visibleDocumentRect == rect) return
        visibleDocumentRect = rect?.let(::RectF)
        invalidate()
    }

    internal fun mathWidgetScreenBounds(widgetId: Long): RectF? {
        val scene = snapshot ?: return null
        val widget = scene.mathWidgets.firstOrNull { it.id == widgetId } ?: return null
        return widget.documentBounds().also { bounds ->
            (presentedViewportTransform ?: scene.viewport.transform).documentToScreenMatrix().mapRect(bounds)
        }
    }

    fun setViewportTransformPresentation(presentedTransform: CanvasViewportTransform?) {
        if (presentedViewportTransform == presentedTransform) return
        presentedViewportTransform = presentedTransform
        // Draw with the live transform inside this View. Moving the retained whole View would let
        // Android clip objects against the frozen local viewport before they move onto screen.
        pivotX = 0f
        pivotY = 0f
        scaleX = 1f
        scaleY = 1f
        translationX = 0f
        translationY = 0f
        invalidate()
    }

    /**
     * Profile only: (traversal token, end of this view's recording). The layer host's draw stamp is the last
     * child's end of recording; without this, a traversal that redrew PDF and images but not ink stamped at the
     * PDF's end and left this view's recording out.
     */
    internal var onMeasurementDrawn: ((Long, Long) -> Unit)? = null

    override fun onDraw(canvas: Canvas) {
        com.lavacrafter.notes.performance.MeasurementTrace.section("p8b:content-onDraw") { drawContentLayer(canvas) }
        val drawn = onMeasurementDrawn ?: return
        if (CanvasPerformanceMetrics.measurement == null) return
        drawn(com.lavacrafter.notes.performance.CanvasMeasurementTraversal.current(rootView),
            android.os.SystemClock.elapsedRealtimeNanos())
    }

    // Called only from onDraw, inside its trace section, so super.onDraw still runs as part of onDraw.
    @SuppressLint("WrongCall")
    private fun drawContentLayer(canvas: Canvas) {
        super.onDraw(canvas)
        val scene = snapshot ?: return
        val viewportRect = visibleDocumentRect ?: scene.viewport.documentRect

        canvas.save()
        val drawTransform = presentedViewportTransform ?: scene.viewport.transform
        canvas.concat(drawTransform.documentToScreenMatrix())
        val observations = if (BuildConfig.DEBUG) mutableListOf<ImageRenderObservation>() else null
        var visibleImages = 0
        try {
            compositor.contentNodes(scene).forEach { node ->
                when (node.kind) {
                    CanvasSceneLayerKind.Image -> {
                        val result = drawImageNode(canvas, scene, node, viewportRect)
                        if (observations != null) {
                            if (result.wasVisible) visibleImages += 1
                            result.observation?.let(observations::add)
                        }
                    }
                    CanvasSceneLayerKind.Math -> drawMathNode(canvas, scene, node, viewportRect)
                    else -> Unit
                }
            }
        } finally {
            canvas.restore()
        }
        if (BuildConfig.DEBUG) {
            val debugObservations = requireNotNull(observations)
            val coordinator = imageCoordinatorSnapshotProvider?.invoke()
            ImageRenderDebugDiagnostics.publish(
                ImageRenderDebugSnapshot(
                    noteId = scene.noteId,
                    branchId = scene.branchId,
                    motionState = imageMotionState,
                    anchorGeneration = imageAnchorGeneration,
                    demandRevision = imageDemandRevision,
                    visibleImageCount = visibleImages,
                    missingVisibleImageCount = visibleImages - debugObservations.size,
                    belowQualityFloorVisibleCount = debugObservations.count {
                        it.effectiveDensity + 0.0001f < ImageRenderDebugDiagnostics.MIN_VISIBLE_EFFECTIVE_DENSITY
                    },
                    minimumVisibleEffectiveDensity = debugObservations.minOfOrNull(ImageRenderObservation::effectiveDensity),
                    maximumTargetDimensionPx = debugObservations.maxOfOrNull(ImageRenderObservation::targetMaxDimensionPx),
                    minimumPresentedDimensionPx = debugObservations.minOfOrNull(ImageRenderObservation::presentedMaxDimensionPx),
                    queuedCount = coordinator?.queuedCount ?: 0,
                    renderingKeyPresent = coordinator?.renderingKey != null,
                ),
            )
        }
        CanvasSceneDiagnostics.record("document-content", scene)
    }

    private data class ImageNodeDrawResult(
        val wasVisible: Boolean,
        val observation: ImageRenderObservation?,
    )

    private fun drawImageNode(
        canvas: Canvas,
        scene: CanvasSceneSnapshot,
        node: CanvasSceneLayerDescriptor,
        viewportRect: RectF,
    ): ImageNodeDrawResult {
        val image = node.sourceIndex?.let(scene.imageObjects::getOrNull)
            ?: return ImageNodeDrawResult(false, null)
        val pageSpec = scene.pageLayout?.pageSpec(image.pageIndex)
        val pageTop = pageSpec?.topPx ?: 0f
        val pageLeft = pageSpec?.let { scene.pageLayout.pageLeft(it) } ?: 0f
        val bounds = imageObjectSelectionBounds(image, scene.pageLayout)?.toRectF()
            ?: image.documentBounds(pageTop, pageLeft)
        if (!RectF.intersects(bounds, viewportRect)) return ImageNodeDrawResult(false, null)

        val saveCount = canvas.save()
        val observation = try {
            CanvasPerformanceMetrics.recordImageRendererEntry()
            pageSpec?.let { canvas.clipRect(scene.pageLayout.pageRect(it)) }
            imageRenderer?.renderImage(
                canvas = canvas,
                imageObject = image,
                noteId = scene.noteId,
                pageTopPx = pageTop,
                pageLeftPx = pageLeft,
                scale = imageDisplayScale ?: scene.viewport.transform.safeScale,
                collectObservation = BuildConfig.DEBUG,
            )
        } finally {
            canvas.restoreToCount(saveCount)
        }
        return ImageNodeDrawResult(true, observation)
    }

    private fun drawMathNode(
        canvas: Canvas,
        scene: CanvasSceneSnapshot,
        node: CanvasSceneLayerDescriptor,
        viewportRect: RectF,
    ) {
        val widget = node.sourceIndex?.let(scene.mathWidgets::getOrNull) ?: return
        if (widget.id in hiddenMathWidgetIds) return
        if (!shouldEnterMathRenderer(widget, viewportRect)) {
            CanvasPerformanceMetrics.recordMathOffscreenSkip()
            return
        }
        mathRenderer.drawBody(
            canvas = canvas,
            widget = widget,
            zoom = (presentedViewportTransform ?: scene.viewport.transform).safeScale,
            visibleDocumentRect = viewportRect,
        )
    }
}

internal fun shouldEnterMathRenderer(widget: MathWidget, viewportRect: RectF): Boolean {
    return widget.rendersContentOutsideBounds() || RectF.intersects(widget.documentBounds(), viewportRect)
}
