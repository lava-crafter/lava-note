package com.lavacrafter.lavanote.model

import android.util.Size

enum class CanvasFormat {
    INFINITE,
    A4,
    US_LETTER,
    US_LEGAL
}

enum class CanvasOrientation {
    PORTRAIT,
    LANDSCAPE
}

data class CanvasConfig(
    val format: CanvasFormat = CanvasFormat.INFINITE,
    val orientation: CanvasOrientation = CanvasOrientation.PORTRAIT
) {
    val dimensions: Size?
        get() {
            val portraitSize = when (format) {
                CanvasFormat.INFINITE -> return null
                CanvasFormat.A4 -> Size(794, 1123)
                CanvasFormat.US_LETTER -> Size(816, 1056)
                CanvasFormat.US_LEGAL -> Size(816, 1344)
            }

            return when (orientation) {
                CanvasOrientation.PORTRAIT -> portraitSize
                CanvasOrientation.LANDSCAPE -> Size(portraitSize.height, portraitSize.width)
            }
        }
}
