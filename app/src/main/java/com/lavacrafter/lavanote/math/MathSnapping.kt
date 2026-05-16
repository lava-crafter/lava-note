package com.lavacrafter.notes.math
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


import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.model.CanvasViewportTransform
import kotlin.math.roundToInt

fun snapIntegerPointForStylus(
    documentPoint: Offset,
    screenPoint: Offset,
    viewportTransform: CanvasViewportTransform,
    maxScreenDistancePx: Float = 24f
): Offset {
    val snappedPoint = Offset(
        x = documentPoint.x.roundToInt().toFloat(),
        y = documentPoint.y.roundToInt().toFloat()
    )
    val snappedScreenPoint = viewportTransform.documentToScreen(snappedPoint)
    return if (distance(snappedScreenPoint, screenPoint) <= maxScreenDistancePx) {
        snappedPoint
    } else {
        documentPoint
    }
}
