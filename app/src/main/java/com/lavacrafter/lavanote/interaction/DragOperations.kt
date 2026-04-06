package com.lavacrafter.lavanote.interaction

import android.graphics.Matrix
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.lavanote.math.GeoObject
import com.lavacrafter.lavanote.math.GeoObjectAnchor
import com.lavacrafter.lavanote.math.MathWidget
import com.lavacrafter.lavanote.math.MathWidgetAnchorHit
import com.lavacrafter.lavanote.math.MathWidgetFrameHandle
import com.lavacrafter.lavanote.math.constraintLineOrNull
import com.lavacrafter.lavanote.math.calculateMathWidgetBounds
import com.lavacrafter.lavanote.math.distance
import com.lavacrafter.lavanote.math.midpoint
import com.lavacrafter.lavanote.math.expanded
import com.lavacrafter.lavanote.math.projectPointToLine
import com.lavacrafter.lavanote.math.safeCenter
import kotlin.math.atan2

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
            newLeft = currentPointer.x
            newTop = currentPointer.y
        }
        MathWidgetFrameHandle.TOP_CENTER -> newTop = currentPointer.y
        MathWidgetFrameHandle.TOP_RIGHT -> {
            newRight = currentPointer.x
            newTop = currentPointer.y
        }
        MathWidgetFrameHandle.RIGHT_CENTER -> newRight = currentPointer.x
        MathWidgetFrameHandle.BOTTOM_RIGHT -> {
            newRight = currentPointer.x
            newBottom = currentPointer.y
        }
        MathWidgetFrameHandle.BOTTOM_CENTER -> newBottom = currentPointer.y
        MathWidgetFrameHandle.BOTTOM_LEFT -> {
            newLeft = currentPointer.x
            newBottom = currentPointer.y
        }
        MathWidgetFrameHandle.LEFT_CENTER -> newLeft = currentPointer.x
        else -> Unit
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
            val movedPoint = Offset(geoObject.x + contentDelta.x, geoObject.y + contentDelta.y)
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
                    val newRadius = distance(Offset(anchorX, anchorY), Offset(geoObject.centerX, geoObject.centerY)).coerceAtLeast(0.001f)
                    geoObject.copy(radius = newRadius)
                }
                else -> geoObject
            }
        }
        is GeoObject.FunctionGraph -> geoObject
    }
    updatedObjects[anchorHit.objectIndex] = updatedObject

    val expandedViewport = widget.expandViewportFor(updatedObject.boundsOrNull())
    return widget.copy(
        geoObjects = updatedObjects,
        contentViewport = expandedViewport
    )
}

fun translateMathWidgetObject(widget: MathWidget, objectIndex: Int, delta: Offset): MathWidget {
    if (objectIndex !in widget.geoObjects.indices) {
        return widget
    }
    val updatedObjects = widget.geoObjects.toMutableList()
    updatedObjects[objectIndex] = updatedObjects[objectIndex].translatedBy(delta.x, delta.y)
    val updatedViewport = calculateMathWidgetBounds(updatedObjects)?.expanded(48f) ?: widget.contentViewport
    return widget.copy(
        geoObjects = updatedObjects,
        contentViewport = updatedViewport
    )
}

fun applyMathWidgetTransform(widget: MathWidget, matrix: Matrix): MathWidget {
    return widget.copy(
        geoObjects = widget.geoObjects.map { it.transformedBy(matrix) },
        contentViewport = calculateMathWidgetBounds(widget.geoObjects.map { it.transformedBy(matrix) })?.expanded(48f) ?: widget.contentViewport
    )
}
