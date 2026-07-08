package com.lavacrafter.notes

import android.content.Context
import android.graphics.RectF
import android.util.AttributeSet
import android.util.Size
import android.view.View
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.ink.PageBackgroundRenderer
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetRenderer
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout

data class PageBackgroundRenderInputs(
    val drawingData: DrawingData,
    val canvasConfig: CanvasConfig,
    val canvasDimensions: Size?,
    val viewportTransform: CanvasViewportTransform,
    val renderScaleBucket: Float,
    val viewportRect: RectF?,
    val pageLayout: PageLayout?,
    val pageGapPx: Float,
    val noteId: Long?,
    val pageContents: List<PageContentData>,
    val noteContentFileStore: NoteContentFileStore?,
    val embedWidgets: List<MathWidget>,
)

class PageBackgroundView : View {
    private val pageBackgroundRenderer: PageBackgroundRenderer
    private val mathWidgetRenderer = MathWidgetRenderer()
    private var presentedViewportTransformBase: CanvasViewportTransform? = null

    @JvmOverloads
    constructor(
        context: Context,
        attrs: AttributeSet? = null,
        defStyleAttr: Int = 0,
    ) : this(
        context = context,
        attrs = attrs,
        defStyleAttr = defStyleAttr,
        pageBackgroundRenderer = PageBackgroundRenderer(context),
    )

    internal constructor(
        context: Context,
        attrs: AttributeSet? = null,
        defStyleAttr: Int = 0,
        pageBackgroundRenderer: PageBackgroundRenderer,
    ) : super(context, attrs, defStyleAttr) {
        this.pageBackgroundRenderer = pageBackgroundRenderer
    }

    private var drawingData: DrawingData? = null
    private var canvasConfig: CanvasConfig = CanvasConfig()
    private var canvasDimensions: Size? = null
    private var viewportTransform: CanvasViewportTransform = CanvasViewportTransform(1f, 0f, 0f)
    private var renderScaleBucket: Float = 1f
    private var viewportRect: RectF? = null
    private var pageLayout: PageLayout? = null
    private var pageGapPx: Float = 0f
    private var noteId: Long? = null
    private var pageContents: List<PageContentData> = emptyList()
    private var noteContentFileStore: NoteContentFileStore? = null
    private var embedWidgets: List<MathWidget> = emptyList()

    init {
        setWillNotDraw(false)
        setLayerType(View.LAYER_TYPE_HARDWARE, null)
        com.lavacrafter.notes.ink.pdf.PdfRenderCoordinator.shared(context)?.setOnSnapshotCachedListener {
            postInvalidateOnAnimation()
        }
        com.lavacrafter.notes.ink.image.ImageRenderCoordinator.shared().setOnSnapshotCachedListener {
            postInvalidateOnAnimation()
        }
    }

    fun applyRenderInputs(inputs: PageBackgroundRenderInputs): Boolean {
        var changed = false
        if (drawingData !== inputs.drawingData) {
            drawingData = inputs.drawingData
            changed = true
        }
        if (canvasConfig != inputs.canvasConfig) {
            canvasConfig = inputs.canvasConfig
            changed = true
        }
        if (canvasDimensions != inputs.canvasDimensions) {
            canvasDimensions = inputs.canvasDimensions
            changed = true
        }
        if (viewportTransform != inputs.viewportTransform) {
            viewportTransform = inputs.viewportTransform
            changed = true
        }
        if (renderScaleBucket != inputs.renderScaleBucket) {
            renderScaleBucket = inputs.renderScaleBucket
            changed = true
        }
        if (!sameRectF(viewportRect, inputs.viewportRect)) {
            viewportRect = inputs.viewportRect?.let(::RectF)
            changed = true
        }
        val currentLayoutSignature = pageLayout?.renderSignature
        val nextLayoutSignature = inputs.pageLayout?.renderSignature
        if (pageLayout !== inputs.pageLayout || currentLayoutSignature != nextLayoutSignature) {
            pageLayout = inputs.pageLayout
            changed = true
        }
        if (pageGapPx != inputs.pageGapPx) {
            pageGapPx = inputs.pageGapPx
            changed = true
        }
        if (noteId != inputs.noteId) {
            noteId = inputs.noteId
            changed = true
        }
        if (pageContents != inputs.pageContents) {
            pageContents = inputs.pageContents
            changed = true
        }
        if (noteContentFileStore != inputs.noteContentFileStore) {
            noteContentFileStore = inputs.noteContentFileStore
            changed = true
        }
        if (embedWidgets != inputs.embedWidgets) {
            embedWidgets = inputs.embedWidgets
            changed = true
        }
        return changed
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)

        val state = InkHistoryRenderState(
            drawingData = drawingData,
            hiddenStrokeIds = emptySet(),
            canvasConfig = canvasConfig,
            canvasDimensions = canvasDimensions,
            pageLayout = pageLayout,
            pageGapPx = pageGapPx,
            viewportTransform = viewportTransform,
            renderScaleBucket = renderScaleBucket,
            viewportRect = viewportRect?.let(::RectF),
            contentRevision = drawingData?.contentRevision ?: 0L,
            noteId = noteId,
            pageContents = pageContents,
            noteContentFileStore = noteContentFileStore,
            pageBackgroundRenderer = pageBackgroundRenderer,
            renderImageObjects = false,
            renderPageBackgrounds = true,
        )

        canvas.save()
        try {
            canvas.concat(viewportTransform.documentToScreenMatrix())
            val currentLayout = pageLayout
            if (currentLayout != null) {
                val expandedVisibleRect = viewportRect?.let { visible ->
                    RectF(visible).apply {
                        left -= 500f
                        top -= 500f
                        right += 500f
                        bottom += 500f
                    }
                }
                val pageSpecsToRender = if (expandedVisibleRect != null) {
                    currentLayout.visiblePageSpecs(expandedVisibleRect)
                } else {
                    currentLayout.orderedPageSpecs()
                }
                pageSpecsToRender.forEach { pageSpec ->
                    val pageRect = currentLayout.pageRect(pageSpec)
                    if (expandedVisibleRect != null && !RectF.intersects(pageRect, expandedVisibleRect)) {
                        return@forEach
                    }
                    pageBackgroundRenderer.renderPage(
                        canvas = canvas,
                        pageIndex = pageSpec.index,
                        pageRect = pageRect,
                        viewportRect = viewportRect,
                        state = state,
                    )
                }
            } else {
                val dimensions = canvasDimensions ?: canvasConfig.dimensions
                if (dimensions != null) {
                    pageBackgroundRenderer.renderPage(
                        canvas = canvas,
                        pageIndex = 0,
                        pageRect = RectF(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat()),
                        viewportRect = viewportRect,
                        state = state,
                    )
                }
            }
            embedWidgets.forEach { widget ->
                mathWidgetRenderer.drawBody(
                    canvas = canvas,
                    widget = widget,
                    zoom = viewportTransform.safeScale,
                    visibleDocumentRect = viewportRect,
                )
            }
        } finally {
            canvas.restore()
        }
    }

    fun setViewportTransformPresentation(presentedViewportTransform: CanvasViewportTransform?) {
        if (presentedViewportTransform == null) {
            presentedViewportTransformBase = null
            pivotX = 0f
            pivotY = 0f
            scaleX = 1f
            scaleY = 1f
            translationX = 0f
            translationY = 0f
            return
        }

        val baseTransform = presentedViewportTransformBase ?: viewportTransform.also {
            presentedViewportTransformBase = it
        }
        val scaleRatio = presentedViewportTransform.safeScale / baseTransform.safeScale
        pivotX = 0f
        pivotY = 0f
        scaleX = scaleRatio
        scaleY = scaleRatio
        translationX = (
            (baseTransform.screenOriginDocumentX - presentedViewportTransform.screenOriginDocumentX) *
                presentedViewportTransform.safeScale.toDouble()
            ).toFloat()
        translationY = if (presentedViewportTransform.invertYAxis) {
            (
                (presentedViewportTransform.screenOriginDocumentY - baseTransform.screenOriginDocumentY) *
                    presentedViewportTransform.safeScale.toDouble()
                ).toFloat()
        } else {
            (
                (baseTransform.screenOriginDocumentY - presentedViewportTransform.screenOriginDocumentY) *
                    presentedViewportTransform.safeScale.toDouble()
                ).toFloat()
        }
    }

    private fun sameRectF(left: RectF?, right: RectF?): Boolean {
        if (left == null || right == null) {
            return left == null && right == null
        }
        return left.left == right.left &&
            left.top == right.top &&
            left.right == right.right &&
            left.bottom == right.bottom
    }
}
