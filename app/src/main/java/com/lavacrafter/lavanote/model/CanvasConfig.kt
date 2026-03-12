package com.lavacrafter.lavanote.model

import android.util.Size

private const val CANVAS_PREF_DELIMITER = "|"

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

fun CanvasConfig.toPreferenceValue(): String = "${format.name}$CANVAS_PREF_DELIMITER${orientation.name}"

fun canvasConfigFromPreference(value: String?): CanvasConfig {
    if (value.isNullOrBlank()) {
        return CanvasConfig()
    }

    val parts = value.split(CANVAS_PREF_DELIMITER)
    if (parts.size != 2) {
        return CanvasConfig()
    }

    val format = try {
        CanvasFormat.valueOf(parts[0])
    } catch (_: IllegalArgumentException) {
        CanvasFormat.INFINITE
    }

    val orientation = try {
        CanvasOrientation.valueOf(parts[1])
    } catch (_: IllegalArgumentException) {
        CanvasOrientation.PORTRAIT
    }

    return CanvasConfig(format = format, orientation = orientation)
}
