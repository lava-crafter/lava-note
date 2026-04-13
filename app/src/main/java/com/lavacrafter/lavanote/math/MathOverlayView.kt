package com.lavacrafter.lavanote.math

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.lavacrafter.lavanote.model.CanvasViewportTransform

class MathOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {
    private val transformMatrix = Matrix()
    private val renderer = MathWidgetRenderer()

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
                renderer.draw(
                    canvas = canvas,
                    widget = widget,
                    viewport = visibleRect,
                    zoom = viewportTransform.safeScale,
                    selected = isSelected || isPreview,
                    showAnchors = showAnchors || isSelected || isPreview,
                    showWidgetChrome = showWidgetChrome
                )
            }
            preview.forEach { widget ->
                renderer.draw(
                    canvas = canvas,
                    widget = widget,
                    viewport = visibleRect,
                    zoom = viewportTransform.safeScale,
                    selected = false,
                    showAnchors = false,
                    showWidgetChrome = showWidgetChrome
                )
            }
        } finally {
            canvas.restore()
        }
    }
}
