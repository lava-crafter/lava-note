package com.lavacrafter.notes.interaction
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


import android.graphics.Matrix
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.GeoObjectAnchor
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetAnchorHit
import com.lavacrafter.notes.math.MathWidgetFrameHandle
import com.lavacrafter.notes.math.MathPoint
import com.lavacrafter.notes.math.constraintLineOrNull
import com.lavacrafter.notes.math.calculateMathWidgetBounds
import com.lavacrafter.notes.math.expanded
import com.lavacrafter.notes.math.projectPointToLine
import com.lavacrafter.notes.math.safeCenter
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

private fun MathWidget.reframeToGeometry(updatedObjects: List<GeoObject>): MathWidget {
    val updatedBounds = calculateMathWidgetBounds(updatedObjects)?.expanded(48f) ?: return copy(geoObjects = updatedObjects)
    return copy(
        geoObjects = updatedObjects,
        bounds = RectF(updatedBounds),
        contentViewport = RectF(updatedBounds)
    )
}

fun moveMathWidgetBy(widget: MathWidget, delta: Offset): MathWidget {
    return widget.moveBy(delta.x, delta.y)
}

fun resizeMathWidgetFrame(
    widget: MathWidget,
    handle: MathWidgetFrameHandle,
    startBounds: RectF,
    currentPointer: Offset,
    minSizePx: Float = 96f
): MathWidget {
    if (handle == MathWidgetFrameHandle.NONE || handle == MathWidgetFrameHandle.MOVE || handle == MathWidgetFrameHandle.ROTATE) {
        return widget
    }
    val framePointer = currentPointer.toMathWidgetFrame(widget, startBounds)
    if (widget.isEmbedWidget()) {
        return resizeMathEmbedFrame(widget, handle, startBounds, framePointer, minSizePx)
    }

    val left = startBounds.left
    val top = startBounds.top
    val right = startBounds.right
    val bottom = startBounds.bottom
    var newLeft = left
    var newTop = top
    var newRight = right
    var newBottom = bottom

    when (handle) {
        MathWidgetFrameHandle.TOP_LEFT -> {
            newLeft = framePointer.x
            newTop = framePointer.y
        }
        MathWidgetFrameHandle.TOP_CENTER -> newTop = framePointer.y
        MathWidgetFrameHandle.TOP_RIGHT -> {
            newRight = framePointer.x
            newTop = framePointer.y
        }
        MathWidgetFrameHandle.RIGHT_CENTER -> newRight = framePointer.x
        MathWidgetFrameHandle.BOTTOM_RIGHT -> {
            newRight = framePointer.x
            newBottom = framePointer.y
        }
        MathWidgetFrameHandle.BOTTOM_CENTER -> newBottom = framePointer.y
        MathWidgetFrameHandle.BOTTOM_LEFT -> {
            newLeft = framePointer.x
            newBottom = framePointer.y
        }
        MathWidgetFrameHandle.LEFT_CENTER -> newLeft = framePointer.x
    }

    if (newRight - newLeft < minSizePx) {
        val centerX = (newLeft + newRight) * 0.5f
        newLeft = centerX - minSizePx * 0.5f
        newRight = centerX + minSizePx * 0.5f
    }
    if (newBottom - newTop < minSizePx) {
        val centerY = (newTop + newBottom) * 0.5f
        newTop = centerY - minSizePx * 0.5f
        newBottom = centerY + minSizePx * 0.5f
    }

    return widget.resizeTo(RectF(newLeft, newTop, newRight, newBottom))
}

private fun Offset.toMathWidgetFrame(widget: MathWidget, frame: RectF): Offset {
    if (widget.rotationDegrees == 0f) return this
    val point = floatArrayOf(x, y)
    Matrix().apply {
        postRotate(-widget.rotationDegrees, frame.centerX(), frame.centerY())
    }.mapPoints(point)
    return Offset(point[0], point[1])
}

private fun resizeMathEmbedFrame(
    widget: MathWidget,
    handle: MathWidgetFrameHandle,
    startBounds: RectF,
    currentPointer: Offset,
    minSizePx: Float,
): MathWidget {
    val startWidth = startBounds.right - startBounds.left
    val startHeight = startBounds.bottom - startBounds.top
    val aspectRatio = (startWidth / startHeight).takeIf { it.isFinite() && it > 0f } ?: 1f
    val anchor = when (handle) {
        MathWidgetFrameHandle.TOP_LEFT -> Offset(startBounds.right, startBounds.bottom)
        MathWidgetFrameHandle.TOP_RIGHT -> Offset(startBounds.left, startBounds.bottom)
        MathWidgetFrameHandle.BOTTOM_RIGHT -> Offset(startBounds.left, startBounds.top)
        MathWidgetFrameHandle.BOTTOM_LEFT -> Offset(startBounds.right, startBounds.top)
        else -> return widget
    }
    val requestedWidth = kotlin.math.abs(currentPointer.x - anchor.x)
    val requestedHeight = kotlin.math.abs(currentPointer.y - anchor.y)
    val widthFromHeight = requestedHeight * aspectRatio
    val heightFromWidth = requestedWidth / aspectRatio
    var width = max(requestedWidth, widthFromHeight)
    var height = width / aspectRatio

    val minWidth = max(minSizePx, minSizePx * aspectRatio)
    val minHeight = max(minSizePx, minSizePx / aspectRatio)
    if (width < minWidth) {
        width = minWidth
        height = width / aspectRatio
    }
    if (height < minHeight) {
        height = minHeight
        width = height * aspectRatio
    }

    val newBounds = when (handle) {
        MathWidgetFrameHandle.TOP_LEFT -> RectF().apply {
            left = anchor.x - width
            top = anchor.y - height
            right = anchor.x
            bottom = anchor.y
        }
        MathWidgetFrameHandle.TOP_RIGHT -> RectF().apply {
            left = anchor.x
            top = anchor.y - height
            right = anchor.x + width
            bottom = anchor.y
        }
        MathWidgetFrameHandle.BOTTOM_RIGHT -> RectF().apply {
            left = anchor.x
            top = anchor.y
            right = anchor.x + width
            bottom = anchor.y + height
        }
        MathWidgetFrameHandle.BOTTOM_LEFT -> RectF().apply {
            left = anchor.x - width
            top = anchor.y
            right = anchor.x
            bottom = anchor.y + height
        }
        else -> RectF().apply {
            left = startBounds.left
            top = startBounds.top
            right = startBounds.right
            bottom = startBounds.bottom
        }
    }
    return widget.resizeTo(
        RectF().apply {
            left = min(newBounds.left, newBounds.right)
            top = min(newBounds.top, newBounds.bottom)
            right = max(newBounds.left, newBounds.right)
            bottom = max(newBounds.top, newBounds.bottom)
        },
    )
}

fun rotateMathWidgetContent(
    widget: MathWidget,
    startPointer: Offset,
    currentPointer: Offset,
    pivot: Offset = widget.contentViewportOrDefault().safeCenter()
): MathWidget {
    val startAngle = atan2((startPointer.y - pivot.y).toDouble(), (startPointer.x - pivot.x).toDouble())
    val currentAngle = atan2((currentPointer.y - pivot.y).toDouble(), (currentPointer.x - pivot.x).toDouble())
    val deltaDegrees = Math.toDegrees((currentAngle - startAngle))
    val updatedMatrix = Matrix(widget.transform).apply {
        postRotate(deltaDegrees.toFloat(), pivot.x, pivot.y)
    }
    return widget.copy(transform = updatedMatrix)
}

fun moveMathWidgetAnchor(
    widget: MathWidget,
    anchorHit: MathWidgetAnchorHit,
    contentDelta: Offset
): MathWidget {
    if (anchorHit.objectIndex !in widget.geoObjects.indices) {
        return widget
    }

    val updatedObjects = widget.geoObjects.toMutableList()
    val updatedObject = when (val geoObject = updatedObjects[anchorHit.objectIndex]) {
        is GeoObject.Point -> {
            val movedPoint = MathPoint(geoObject.x + contentDelta.x, geoObject.y + contentDelta.y)
            val constrainedLine = geoObject.constraintLineOrNull()
            val snappedPoint = constrainedLine?.let { projectPointToLine(movedPoint, it) } ?: movedPoint
            geoObject.copy(x = snappedPoint.x, y = snappedPoint.y)
        }
        is GeoObject.LineSegment -> {
            when (anchorHit.anchorIndex) {
                0 -> geoObject.copy(startX = geoObject.startX + contentDelta.x, startY = geoObject.startY + contentDelta.y)
                1 -> geoObject.copy(endX = geoObject.endX + contentDelta.x, endY = geoObject.endY + contentDelta.y)
                else -> geoObject
            }
        }
        is GeoObject.Circle -> {
            when (anchorHit.anchorIndex) {
                0 -> geoObject.copy(centerX = geoObject.centerX + contentDelta.x, centerY = geoObject.centerY + contentDelta.y)
                1 -> {
                    val anchorX = geoObject.centerX + geoObject.radius + contentDelta.x
                    val anchorY = geoObject.centerY + contentDelta.y
                    val newRadius = hypot(anchorX - geoObject.centerX, anchorY - geoObject.centerY).coerceAtLeast(0.001)
                    geoObject.copy(radius = newRadius)
                }
                else -> geoObject
            }
        }
        is GeoObject.FunctionGraph -> geoObject
        is GeoObject.Curve -> geoObject
    }
    updatedObjects[anchorHit.objectIndex] = updatedObject

    return widget.reframeToGeometry(updatedObjects)
}

fun translateMathWidgetObject(widget: MathWidget, objectIndex: Int, delta: Offset): MathWidget {
    if (objectIndex !in widget.geoObjects.indices) {
        return widget
    }
    val updatedObjects = widget.geoObjects.toMutableList()
    updatedObjects[objectIndex] = updatedObjects[objectIndex].translatedBy(delta.x, delta.y)
    return widget.reframeToGeometry(updatedObjects)
}

fun applyMathWidgetTransform(widget: MathWidget, matrix: Matrix): MathWidget {
    val updatedObjects = widget.geoObjects.map { it.transformedBy(matrix) }
    return widget.reframeToGeometry(updatedObjects)
}
