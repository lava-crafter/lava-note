package com.lavacrafter.notes.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.util.Log
import com.lavacrafter.notes.StrokePreviewRenderer
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetRenderer
import com.lavacrafter.notes.math.drawMathWidget
import com.lavacrafter.notes.math.isRenderableOnMainNote
import com.lavacrafter.notes.math.resolveMathEmbedWidgets
import java.io.FileOutputStream

/** Renders the note-library preview without owning document persistence decisions. */
internal class NotePreviewGenerator(
    private val fileStore: NoteContentFileStore,
    private val mathWidgetRenderer: MathWidgetRenderer = MathWidgetRenderer(),
) {
    fun generate(
        noteId: Long,
        strokes: List<Stroke>,
        mathWidgets: List<MathWidget> = emptyList(),
    ): String? {
        val previewMathWidgets = resolvePreviewMathWidgets(mathWidgets)
        if (strokes.isEmpty() && previewMathWidgets.isEmpty()) {
            Log.d(TAG, "generate skipped noteId=$noteId no strokes/math")
            return null
        }

        val bounds = resolveContentBounds(strokes, previewMathWidgets) ?: run {
            Log.w(
                TAG,
                "generate skipped noteId=$noteId invalid bounds strokes=${strokes.size} math=${previewMathWidgets.size}",
            )
            return null
        }
        val bitmap = Bitmap.createBitmap(PREVIEW_SIZE, PREVIEW_SIZE, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            val scaleX = (PREVIEW_SIZE - PREVIEW_PADDING) / bounds.width()
            val scaleY = (PREVIEW_SIZE - PREVIEW_PADDING) / bounds.height()
            val scale = minOf(scaleX, scaleY)
            val offsetX = (PREVIEW_SIZE - bounds.width() * scale) * 0.5f - bounds.left * scale
            val offsetY = (PREVIEW_SIZE - bounds.height() * scale) * 0.5f - bounds.top * scale

            canvas.save()
            canvas.translate(offsetX, offsetY)
            canvas.scale(scale, scale)
            drawMathWidgets(canvas, bounds, previewMathWidgets.filter(MathWidget::isEmbedWidget))
            strokes.forEach { stroke -> StrokePreviewRenderer.drawStroke(canvas, stroke) }
            drawMathWidgets(canvas, bounds, previewMathWidgets.filterNot(MathWidget::isEmbedWidget))
            canvas.restore()

            val previewFile = fileStore.previewFile(noteId)
            previewFile.parentFile?.mkdirs()
            FileOutputStream(previewFile).use { outputStream ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, outputStream)
            }
            Log.d(
                TAG,
                "generate success noteId=$noteId path=${previewFile.absolutePath} bytes=${previewFile.length()} strokes=${strokes.size} math=${previewMathWidgets.size} bounds=$bounds",
            )
            return previewFile.absolutePath
        } finally {
            bitmap.recycle()
        }
    }

    private fun resolveContentBounds(strokes: List<Stroke>, mathWidgets: List<MathWidget>): RectF? {
        val bounds = RectF()
        var hasBounds = false
        strokes.forEach { stroke ->
            if (stroke.points.isNotEmpty()) {
                stroke.points.forEach { point ->
                    if (!hasBounds) {
                        bounds.set(point.x, point.y, point.x, point.y)
                        hasBounds = true
                    } else {
                        if (point.x < bounds.left) bounds.left = point.x
                        if (point.x > bounds.right) bounds.right = point.x
                        if (point.y < bounds.top) bounds.top = point.y
                        if (point.y > bounds.bottom) bounds.bottom = point.y
                    }
                }
            } else {
                val strokeBounds = stroke.bounds ?: return@forEach
                if (!hasBounds) {
                    bounds.set(strokeBounds)
                    hasBounds = true
                } else {
                    bounds.union(strokeBounds)
                }
            }
        }
        mathWidgets.forEach { widget ->
            val widgetBounds = widget.bounds
            if (widgetBounds.width() > 0f && widgetBounds.height() > 0f) {
                if (!hasBounds) {
                    bounds.set(widgetBounds)
                    hasBounds = true
                } else {
                    bounds.union(widgetBounds)
                }
            }
        }
        return bounds.takeIf { hasBounds && it.width() > 0f && it.height() > 0f }
    }

    private fun drawMathWidgets(canvas: Canvas, bounds: RectF, widgets: List<MathWidget>) {
        if (widgets.isEmpty()) return
        val viewport = RectF(bounds)
        widgets.forEach { widget ->
            canvas.drawMathWidget(widget, viewport, zoom = 1f, renderer = mathWidgetRenderer)
        }
    }

    private companion object {
        const val TAG = "NotePreviewGenerator"
        const val PREVIEW_SIZE = 512
        const val PREVIEW_PADDING = 32f
    }
}

internal fun resolvePreviewMathWidgets(mathWidgets: List<MathWidget>): List<MathWidget> {
    return resolveMathEmbedWidgets(mathWidgets).filter { it.isRenderableOnMainNote() }
}
