package com.lavacrafter.notes.canvas.ui

import android.content.Context
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import com.lavacrafter.notes.HistoryCanvasView
import com.lavacrafter.notes.canvas.scene.CanvasDocumentContentView
import com.lavacrafter.notes.ink.InkBackendFactory

/**
 * Owns the physical order of persistent document surfaces. All three children are dispatched by
 * one AndroidView host, while resource-specific views retain their independent caches.
 */
internal class CanvasPersistentLayerHost(
    context: Context,
    historyViewFactory: (Context) -> HistoryCanvasView = { HistoryCanvasView(it) },
) : FrameLayout(context) {
    val backgroundView = HistoryCanvasView(
        context = context,
        historyRenderer = InkBackendFactory.createBackgroundOnlyHistoryRenderer(),
    ).apply {
        setBackgroundColor(Color.rgb(232, 232, 234))
        configurePassiveLayer()
    }

    val contentView = CanvasDocumentContentView(context)

    val historyView = historyViewFactory(context).apply {
        setBackgroundColor(Color.TRANSPARENT)
        configurePassiveLayer()
    }

    init {
        clipChildren = true
        clipToPadding = true
        addFullSize(backgroundView)
        addFullSize(contentView)
        addFullSize(historyView)
    }

    private fun addFullSize(view: View) {
        addView(
            view,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )
    }

    private fun View.configurePassiveLayer() {
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
}
