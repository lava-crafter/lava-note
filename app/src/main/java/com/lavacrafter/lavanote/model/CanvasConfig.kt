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
        return CanvasConfig(CanvasFormat.A4, CanvasOrientation.PORTRAIT)
    }

    val parts = value.split(CANVAS_PREF_DELIMITER)
    if (parts.size != 2) {
        return CanvasConfig(CanvasFormat.A4, CanvasOrientation.PORTRAIT)
    }

    val format = try {
        CanvasFormat.valueOf(parts[0])
    } catch (_: IllegalArgumentException) {
        CanvasFormat.A4
    }

    val orientation = try {
        CanvasOrientation.valueOf(parts[1])
    } catch (_: IllegalArgumentException) {
        CanvasOrientation.PORTRAIT
    }

    return CanvasConfig(format = format, orientation = orientation)
}
