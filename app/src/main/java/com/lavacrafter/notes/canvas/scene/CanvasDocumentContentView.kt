package com.lavacrafter.notes.canvas.scene

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.lavacrafter.notes.data.documentBounds
import com.lavacrafter.notes.imageObjectSelectionBounds
import com.lavacrafter.notes.toRectF
import com.lavacrafter.notes.ink.ImageObjectRenderer
import com.lavacrafter.notes.math.MathWidgetRenderer
import com.lavacrafter.notes.model.CanvasViewportTransform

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
    private val mathRenderer = MathWidgetRenderer()
    private var imageRenderer: ImageObjectRenderer? = null
    private var snapshot: CanvasSceneSnapshot? = null
    private var visibleDocumentRect: RectF? = null
    private var presentedViewportTransformBase: CanvasViewportTransform? = null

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

    fun applyScene(snapshot: CanvasSceneSnapshot): Boolean {
        if (this.snapshot === snapshot) return false
        this.snapshot = snapshot
        postInvalidateOnAnimation()
        return true
    }

    fun setImageRenderer(renderer: ImageObjectRenderer) {
        if (imageRenderer === renderer) return
        imageRenderer = renderer
        postInvalidateOnAnimation()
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
        postInvalidateOnAnimation()
    }

    internal fun mathWidgetScreenBounds(widgetId: Long): RectF? {
        val scene = snapshot ?: return null
        val widget = scene.mathWidgets.firstOrNull { it.id == widgetId } ?: return null
        return RectF(widget.bounds).also { bounds ->
            scene.viewport.transform.documentToScreenMatrix().mapRect(bounds)
        }
    }

    fun setViewportTransformPresentation(presentedTransform: CanvasViewportTransform?) {
        if (presentedTransform == null) {
            presentedViewportTransformBase = null
            pivotX = 0f
            pivotY = 0f
            scaleX = 1f
            scaleY = 1f
            translationX = 0f
            translationY = 0f
            return
        }

        val baseTransform = presentedViewportTransformBase
            ?: snapshot?.viewport?.transform?.also { presentedViewportTransformBase = it }
            ?: return
        val scaleRatio = presentedTransform.safeScale / baseTransform.safeScale
        pivotX = 0f
        pivotY = 0f
        scaleX = scaleRatio
        scaleY = scaleRatio
        translationX = (
            (baseTransform.screenOriginDocumentX - presentedTransform.screenOriginDocumentX) *
                presentedTransform.safeScale.toDouble()
            ).toFloat()
        translationY = if (presentedTransform.invertYAxis) {
            (
                (presentedTransform.screenOriginDocumentY - baseTransform.screenOriginDocumentY) *
                    presentedTransform.safeScale.toDouble()
                ).toFloat()
        } else {
            (
                (baseTransform.screenOriginDocumentY - presentedTransform.screenOriginDocumentY) *
                    presentedTransform.safeScale.toDouble()
                ).toFloat()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val scene = snapshot ?: return
        val viewportRect = visibleDocumentRect ?: scene.viewport.documentRect

        canvas.save()
        canvas.concat(scene.viewport.transform.documentToScreenMatrix())
        try {
            compositor.contentNodes(scene).forEach { node ->
                when (node.kind) {
                    CanvasSceneLayerKind.Image -> drawImageNode(canvas, scene, node, viewportRect)
                    CanvasSceneLayerKind.Math -> drawMathNode(canvas, scene, node, viewportRect)
                    else -> Unit
                }
            }
        } finally {
            canvas.restore()
        }
        CanvasSceneDiagnostics.record("document-content", scene)
    }

    private fun drawImageNode(
        canvas: Canvas,
        scene: CanvasSceneSnapshot,
        node: CanvasSceneLayerDescriptor,
        viewportRect: RectF,
    ) {
        val image = node.sourceIndex?.let(scene.imageObjects::getOrNull) ?: return
        val pageSpec = scene.pageLayout?.pageSpec(image.pageIndex)
        val pageTop = pageSpec?.topPx ?: 0f
        val pageLeft = pageSpec?.let { scene.pageLayout.pageLeft(it) } ?: 0f
        val bounds = imageObjectSelectionBounds(image, scene.pageLayout)?.toRectF()
            ?: image.documentBounds(pageTop, pageLeft)
        if (!RectF.intersects(bounds, viewportRect)) return

        val saveCount = canvas.save()
        try {
            pageSpec?.let { canvas.clipRect(scene.pageLayout.pageRect(it)) }
            imageRenderer?.renderImage(
                canvas = canvas,
                imageObject = image,
                noteId = scene.noteId,
                pageTopPx = pageTop,
                pageLeftPx = pageLeft,
                scale = scene.viewport.transform.safeScale,
            )
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    private fun drawMathNode(
        canvas: Canvas,
        scene: CanvasSceneSnapshot,
        node: CanvasSceneLayerDescriptor,
        viewportRect: RectF,
    ) {
        val widget = node.sourceIndex?.let(scene.mathWidgets::getOrNull) ?: return
        if (widget.id in hiddenMathWidgetIds) return
        mathRenderer.drawBody(
            canvas = canvas,
            widget = widget,
            zoom = scene.viewport.transform.safeScale,
            visibleDocumentRect = viewportRect,
        )
    }
}
