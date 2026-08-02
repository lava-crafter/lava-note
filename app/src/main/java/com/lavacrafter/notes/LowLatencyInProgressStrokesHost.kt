package com.lavacrafter.notes

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.os.Trace
import androidx.ink.authoring.InProgressStrokesView

internal class LowLatencyInProgressStrokesHost(context: Context) : android.widget.FrameLayout(context) {
    private var lastClipRect: Rect? = null
    var lastClipStateInvalid: Boolean = false

    val inProgressView: InProgressStrokesView = InProgressStrokesView(context).apply {
        setBackgroundColor(Color.TRANSPARENT)
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    init {
        clipChildren = false
        clipToPadding = false
        addView(inProgressView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        inProgressView.eagerInit()
    }

    fun setClipRect(value: Rect?) {
        if (lastClipRect != value) {
            lastClipRect = value?.let { Rect(it) }
            requestHandoff("clip")
        }
    }

    fun render() {
        requestHandoff("render")
        inProgressView.postInvalidateOnAnimation()
        postInvalidateOnAnimation()
    }

    private fun requestHandoff(reason: String) {
        Trace.beginSection("Ink.requestHandoff:$reason")
        try {
            inProgressView.requestHandoff()
        } finally {
            Trace.endSection()
        }
    }
}
