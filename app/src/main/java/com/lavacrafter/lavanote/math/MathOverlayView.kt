package com.lavacrafter.lavanote.math

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.util.LruCache
import android.view.MotionEvent
import android.view.View
import com.lavacrafter.lavanote.model.CanvasViewportTransform
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class MathOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {
    private companion object {
        const val BODY_BITMAP_CACHE_MAX_KB = 24 * 1024
        const val BODY_BITMAP_MAX_SIDE_PX = 2048
    }

    private val transformMatrix = Matrix()
    private val renderer = MathWidgetRenderer()
    private val bodyBitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        isFilterBitmap = true
        isAntiAlias = true
    }
    private val bodyBitmapCache = object : LruCache<String, Bitmap>(BODY_BITMAP_CACHE_MAX_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return value.allocationByteCount / 1024
        }

        override fun entryRemoved(evicted: Boolean, key: String, oldValue: Bitmap, newValue: Bitmap?) {
            if (oldValue !== newValue && !oldValue.isRecycled) {
                oldValue.recycle()
            }
        }
    }

    var viewportRect: RectF? = null
        set(value) {
            if (field == value) {
                return
            }
            field = value?.let { RectF(it) }
            postInvalidate()
        }

    var showWidgetChrome: Boolean = true
        set(value) {
            if (field == value) {
                return
            }
            field = value
            postInvalidate()
        }

    var selectedWidgetIndex: Int? = null
        set(value) {
            if (field == value) {
                return
            }
            field = value
            postInvalidate()
        }

    var previewWidgetIndex: Int? = null
        set(value) {
            if (field == value) {
                return
            }
            field = value
            postInvalidate()
        }

    var showAnchors: Boolean = false
        set(value) {
            if (field == value) {
                return
            }
            field = value
            postInvalidate()
        }

    var mathWidgets: List<MathWidget> = emptyList()
        set(value) {
            val normalized = value.toList()
            if (field == normalized) {
                return
            }
            field = normalized
            postInvalidate()
        }

    var previewWidgets: List<MathWidget> = emptyList()
        set(value) {
            val normalized = value.toList()
            if (field == normalized) {
                return
            }
            field = normalized
            postInvalidate()
        }

    var viewportTransform: CanvasViewportTransform = CanvasViewportTransform(1f, 0f, 0f)
        set(value) {
            if (field == value) {
                return
            }
            field = value
            transformMatrix.set(value.documentToScreenMatrix())
            postInvalidate()
        }

    init {
        setBackgroundColor(Color.TRANSPARENT)
        setWillNotDraw(false)
    }

    fun refresh() {
        postInvalidate()
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        return false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val visibleRect = viewportRect ?: return
        val widgets = mathWidgets
        val preview = previewWidgets
        if (widgets.isEmpty() && preview.isEmpty()) {
            return
        }

        canvas.save()
        canvas.concat(transformMatrix)
        try {
            widgets.forEachIndexed { index, widget ->
                val isSelected = index == selectedWidgetIndex
                val isPreview = index == previewWidgetIndex
                val showPointCoordinates = widget.measurementDisplayMode.shouldShowPointCoordinates(isSelected || isPreview)
                drawWidget(canvas, widget, visibleRect, viewportTransform.safeScale, isSelected || isPreview, showAnchors || isSelected || isPreview, showWidgetChrome, showPointCoordinates)
            }
            preview.forEach { widget ->
                val showPointCoordinates = widget.measurementDisplayMode.shouldShowPointCoordinates(false)
                drawWidget(canvas, widget, visibleRect, viewportTransform.safeScale, false, false, showWidgetChrome, showPointCoordinates)
            }
        } finally {
            canvas.restore()
        }
    }

    private fun drawWidget(
        canvas: Canvas,
        widget: MathWidget,
        viewport: RectF,
        zoom: Float,
        selected: Boolean,
        showAnchors: Boolean,
        showWidgetChrome: Boolean,
        showPointCoordinates: Boolean
    ) {
        if (!RectF.intersects(widget.bounds, viewport)) {
            return
        }

        val enableBodyBitmapCache = shouldUseBodyBitmapCache(widget, zoom)
        val bitmap = if (enableBodyBitmapCache) {
            val bodyScale = resolveBodyRenderScale(widget, zoom)
            val densityDpi = resources.displayMetrics.densityDpi
            val cacheKey = widget.bodyRenderCacheKey(bodyScale, densityDpi)
            bodyBitmapCache.get(cacheKey)?.takeIf { !it.isRecycled } ?: try {
                renderer.renderBodyBitmap(widget, bodyScale)?.also { renderedBitmap ->
                    if (renderedBitmap.width > 0 && renderedBitmap.height > 0 && bodyBitmapCache.get(cacheKey) == null) {
                        bodyBitmapCache.put(cacheKey, renderedBitmap)
                    }
                }
            } catch (throwable: Throwable) {
                android.util.Log.w("MathOverlayView", "renderBodyBitmap failed for widget=${widget.id}", throwable)
                null
            }
        } else {
            null
        }

        if (bitmap != null && !bitmap.isRecycled) {
            canvas.drawBitmap(bitmap, null, widget.bounds, bodyBitmapPaint)
        } else {
            renderer.drawBody(canvas, widget, zoom, visibleDocumentRect = viewport)
        }

        renderer.drawChrome(
            canvas = canvas,
            widget = widget,
            viewport = viewport,
            zoom = zoom,
            selected = selected,
            showAnchors = showAnchors,
            showWidgetChrome = showWidgetChrome,
            showPointCoordinates = showPointCoordinates
        )
    }

    private fun resolveBodyRenderScale(widget: MathWidget, zoom: Float): Float {
        val width = widget.bounds.width().coerceAtLeast(1f)
        val height = widget.bounds.height().coerceAtLeast(1f)
        val bucketedZoom = if (zoom < 0.8f) 1f else if (zoom < 2.0f) max(1f, zoom).let { (it * 2f).roundToInt() / 2f } else max(1f, zoom).let { (it * 1f).roundToInt() / 1f }
        val maxScaleForSize = min(BODY_BITMAP_MAX_SIDE_PX / width, BODY_BITMAP_MAX_SIDE_PX / height)
        return min(bucketedZoom, maxScaleForSize)
    }

    private fun shouldUseBodyBitmapCache(widget: MathWidget, zoom: Float): Boolean {
        if (widget.geoObjects.any { it is GeoObject.FunctionGraph }) {
            return false
        }
        val projectedMaxSide = max(widget.bounds.width(), widget.bounds.height()) * zoom.coerceAtLeast(0.001f)
        return projectedMaxSide <= BODY_BITMAP_MAX_SIDE_PX * 1.5f
    }
}
