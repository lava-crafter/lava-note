package com.lavacrafter.notes.model
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/


import android.util.Size
import kotlin.math.abs
import kotlin.math.roundToInt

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
    val isInfinite: Boolean
        get() = format == CanvasFormat.INFINITE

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

private val finiteCanvasConfigs = listOf(
    CanvasConfig(CanvasFormat.A4, CanvasOrientation.PORTRAIT),
    CanvasConfig(CanvasFormat.A4, CanvasOrientation.LANDSCAPE),
    CanvasConfig(CanvasFormat.US_LETTER, CanvasOrientation.PORTRAIT),
    CanvasConfig(CanvasFormat.US_LETTER, CanvasOrientation.LANDSCAPE),
    CanvasConfig(CanvasFormat.US_LEGAL, CanvasOrientation.PORTRAIT),
    CanvasConfig(CanvasFormat.US_LEGAL, CanvasOrientation.LANDSCAPE),
)

fun CanvasConfig.toPreferenceValue(): String = "${format.name}$CANVAS_PREF_DELIMITER${orientation.name}"

fun canvasConfigFromNoteStorage(
    formatValue: String?,
    orientationValue: String?,
    width: Float?,
    pageHeight: Float?,
): CanvasConfig {
    val format = formatValue?.let {
        runCatching { CanvasFormat.valueOf(it) }.getOrNull()
    }
    val orientation = orientationValue?.let {
        runCatching { CanvasOrientation.valueOf(it) }.getOrNull()
    } ?: CanvasOrientation.PORTRAIT

    if (format != null) {
        return CanvasConfig(format = format, orientation = orientation)
    }

    if (width == null && pageHeight == null) {
        return CanvasConfig()
    }

    val widthPx = width?.roundToInt() ?: return CanvasConfig()
    val pageHeightPx = pageHeight?.roundToInt() ?: return CanvasConfig()
    return finiteCanvasConfigs.minByOrNull { candidate ->
        val dimensions = candidate.dimensions ?: return@minByOrNull Int.MAX_VALUE
        abs(dimensions.width - widthPx) + abs(dimensions.height - pageHeightPx)
    } ?: CanvasConfig()
}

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
