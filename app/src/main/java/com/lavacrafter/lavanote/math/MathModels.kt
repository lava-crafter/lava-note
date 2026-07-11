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


import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class GeoObjectAnchorKind {
    GENERIC,
    START,
    END,
    CENTER,
    RADIUS,
    CONTROL,
    VERTEX
}

enum class LineRepresentation {
    SEGMENT,
    LINE,
    RAY
}

enum class GraphOrientation {
    Y_OF_X,
    X_OF_Y
}

private const val EXTENDED_LINE_BOUND_LENGTH = 100_000f

@Serializable
enum class MathWidgetInteractionMode {
    DIRECT,
    LOCKED,
    FUNCTION,
    EMBED
}

@Serializable
enum class MathWidgetStorageRole {
    LEGACY,
    WORKSPACE,
    NOTE_PAGE,
    EMBED,
}

@Serializable
enum class MathMeasurementDisplayMode {
    ALWAYS_ON,
    HOVER_TAP_ONLY,
    OFF
}

@Serializable
enum class MathPointDefinitionMode {
    COORDINATE,
    INTEGER,
    INTERSECTION,
    EXTREMUM_MIN,
    EXTREMUM_MAX
}

@Serializable
enum class MathLineDefinitionMode {
    SEGMENT,
    RAY,
    LINE,
    ANGLE
}

@Serializable
enum class MathCircleDefinitionMode {
    RADIUS,
    THREE_POINT
}

@Serializable
data class MathWidgetDependencySpec(
    val groupId: Long,
    val operation: MathEditorOperation,
    val centerX: Float,
    val centerY: Float,
    val pointMode: MathPointDefinitionMode = MathPointDefinitionMode.COORDINATE,
    val lineMode: MathLineDefinitionMode = MathLineDefinitionMode.SEGMENT,
    val circleMode: MathCircleDefinitionMode = MathCircleDefinitionMode.RADIUS,
    val pointX: Float? = null,
    val pointY: Float? = null,
    val pointConstraintWidgetId: Long? = null,
    val pointConstraintLineIndex: Int? = null,
    val lineStartX: Float? = null,
    val lineStartY: Float? = null,
    val lineEndX: Float? = null,
    val lineEndY: Float? = null,
    val lineAngleDegrees: Float? = null,
    val lineLength: Float? = null,
    val circleCenterX: Float? = null,
    val circleCenterY: Float? = null,
    val circleRadius: Float? = null,
    val circleRadiusPointX: Float? = null,
    val circleRadiusPointY: Float? = null,
    val circlePoint1X: Float? = null,
    val circlePoint1Y: Float? = null,
    val circlePoint2X: Float? = null,
    val circlePoint2Y: Float? = null,
    val circlePoint3X: Float? = null,
    val circlePoint3Y: Float? = null,
    val expression: String = "sin(x)",
    val variableName: String = "x",
    val label: String? = null,
    val frameWidthPx: Float = 640f,
    val frameHeightPx: Float = 420f,
    val guessX: Float? = null,
    val guessY: Float? = null,
    val searchStartValue: Float? = null,
    val searchEndValue: Float? = null,
    val searchRadius: Float = 250f,
    val n: Int = 2,
    val angle: Float = 0f,
    val useRadians: Boolean = false,
    val axisStartX: Float? = null,
    val axisStartY: Float? = null,
    val axisEndX: Float? = null,
    val axisEndY: Float? = null,
    val selectedWidgetId: Long? = null,
    val selectedWidgetIds: List<Long> = emptyList(),
    val measurementDisplayMode: MathMeasurementDisplayMode = MathMeasurementDisplayMode.HOVER_TAP_ONLY,
    val sourceWidgetIds: List<Long> = emptyList()
)

enum class MathWidgetFrameHandle {
    NONE,
    MOVE,
    TOP_LEFT,
    TOP_CENTER,
    TOP_RIGHT,
    RIGHT_CENTER,
    BOTTOM_RIGHT,
    BOTTOM_CENTER,
    BOTTOM_LEFT,
    LEFT_CENTER,
    ROTATE
}

data class GeoObjectAnchor(
    val x: Float,
    val y: Float,
    val kind: GeoObjectAnchorKind = GeoObjectAnchorKind.GENERIC
)

data class MathWidgetAnchorHit(
    val widgetId: Long,
    val objectIndex: Int,
    val anchorIndex: Int,
    val anchor: GeoObjectAnchor
)

sealed class MathWidgetPickTarget {
    data class Widget(val widgetId: Long) : MathWidgetPickTarget()
    data class Anchor(val anchorHit: MathWidgetAnchorHit) : MathWidgetPickTarget()
    data class PointOnLine(
        val widgetId: Long,
        val lineIndex: Int,
        val projectedPoint: Offset
    ) : MathWidgetPickTarget()
}

data class MathWidgetFrameHit(
    val widgetIndex: Int,
    val handle: MathWidgetFrameHandle
)

fun chooseAdaptiveGridSpacing(
    baseSpacing: Float,
    zoom: Float,
    minScreenSpacing: Float = 48f,
    maxScreenSpacing: Float = 96f
): Float {
    val safeZoom = zoom.coerceAtLeast(0.001f)
    var spacing = baseSpacing.coerceAtLeast(1f)
    var screenSpacing = spacing * safeZoom
    while (screenSpacing < minScreenSpacing) {
        spacing *= 2f
        screenSpacing *= 2f
    }
    while (screenSpacing > maxScreenSpacing && spacing > 1f) {
        spacing /= 2f
        screenSpacing /= 2f
    }
    return spacing.coerceAtLeast(1f)
}

data class MathMeasurement(
    val label: String,
    val value: Float,
    val unit: String = "",
    val precision: Int = 2
) {
    fun formattedValue(): String {
        val digits = precision.coerceIn(0, 6)
        return if (unit.isBlank()) {
            "%1$.${digits}f".format(value)
        } else {
            "%1$.${digits}f %2\$s".format(value, unit)
        }
    }
}

sealed class GeoObject {
    open fun anchors(): List<GeoObjectAnchor> = emptyList()

    open fun boundsOrNull(): RectF? = null

    open fun measurements(): List<MathMeasurement> = emptyList()

    open fun translatedBy(dx: Float, dy: Float): GeoObject = this

    open fun transformedBy(matrix: Matrix): GeoObject = this

    data class Point(
        val x: Float,
        val y: Float,
        val radius: Float = 10f,
        val color: Int = Color.BLACK,
        val alpha: Float = 1f,
        val label: String? = null,
        val constraintLineWidgetId: Long? = null,
        val constraintLineIndex: Int? = null,
        val constraintLineStartX: Float? = null,
        val constraintLineStartY: Float? = null,
        val constraintLineEndX: Float? = null,
        val constraintLineEndY: Float? = null
    ) : GeoObject() {
        override fun anchors(): List<GeoObjectAnchor> {
            return listOf(GeoObjectAnchor(x = x, y = y, kind = GeoObjectAnchorKind.CENTER))
        }

        override fun boundsOrNull(): RectF {
            return RectF(x - radius, y - radius, x + radius, y + radius)
        }

        override fun measurements(): List<MathMeasurement> {
            val name = label?.takeIf { it.isNotBlank() } ?: "Point"
            return listOf(
                MathMeasurement("$name.x", x, precision = 3),
                MathMeasurement("$name.y", y, precision = 3)
            )
        }

        override fun translatedBy(dx: Float, dy: Float): GeoObject {
            return copy(
                x = x + dx,
                y = y + dy,
                constraintLineStartX = constraintLineStartX?.plus(dx),
                constraintLineStartY = constraintLineStartY?.plus(dy),
                constraintLineEndX = constraintLineEndX?.plus(dx),
                constraintLineEndY = constraintLineEndY?.plus(dy)
            )
        }

        override fun transformedBy(matrix: Matrix): GeoObject {
            val mappedCenter = mapPoint(matrix, x, y)
            val mappedRadius = mapPoint(matrix, x + radius, y)
            val newRadius = hypot(mappedRadius.x - mappedCenter.x, mappedRadius.y - mappedCenter.y).coerceAtLeast(0.001f)
            val mappedConstraintStart = if (constraintLineStartX != null && constraintLineStartY != null) {
                mapPoint(matrix, constraintLineStartX, constraintLineStartY)
            } else {
                null
            }
            val mappedConstraintEnd = if (constraintLineEndX != null && constraintLineEndY != null) {
                mapPoint(matrix, constraintLineEndX, constraintLineEndY)
            } else {
                null
            }
            return copy(
                x = mappedCenter.x,
                y = mappedCenter.y,
                radius = newRadius,
                constraintLineStartX = mappedConstraintStart?.x,
                constraintLineStartY = mappedConstraintStart?.y,
                constraintLineEndX = mappedConstraintEnd?.x,
                constraintLineEndY = mappedConstraintEnd?.y
            )
        }
    }

    data class LineSegment(
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float,
        val strokeWidth: Float = 4f,
        val color: Int = Color.BLACK,
        val alpha: Float = 1f,
        val representation: LineRepresentation = LineRepresentation.SEGMENT,
        val label: String? = null
    ) : GeoObject() {
        override fun anchors(): List<GeoObjectAnchor> {
            return listOf(
                GeoObjectAnchor(x = startX, y = startY, kind = GeoObjectAnchorKind.START),
                GeoObjectAnchor(x = endX, y = endY, kind = GeoObjectAnchorKind.END)
            )
        }

        override fun boundsOrNull(): RectF {
            val halfStroke = strokeWidth * 0.5f
            val endpoints = representedLineEndpoints(
                start = Offset(startX, startY),
                end = Offset(endX, endY),
                representation = representation,
                extension = EXTENDED_LINE_BOUND_LENGTH
            )
            return RectF(
                min(endpoints.first.x, endpoints.second.x) - halfStroke,
                min(endpoints.first.y, endpoints.second.y) - halfStroke,
                max(endpoints.first.x, endpoints.second.x) + halfStroke,
                max(endpoints.first.y, endpoints.second.y) + halfStroke
            )
        }

        override fun measurements(): List<MathMeasurement> {
            val deltaX = endX - startX
            val deltaY = endY - startY
            val length = hypot(deltaX, deltaY)
            val angle = Math.toDegrees(atan2(deltaY.toDouble(), deltaX.toDouble())).toFloat()
            val name = label?.takeIf { it.isNotBlank() } ?: when (representation) {
                LineRepresentation.SEGMENT -> "Segment"
                LineRepresentation.LINE -> "Line"
                LineRepresentation.RAY -> "Ray"
            }
            return listOf(
                MathMeasurement("$name.length", length, precision = 2),
                MathMeasurement("$name.angle", angle, unit = "°", precision = 2)
            )
        }

        override fun translatedBy(dx: Float, dy: Float): GeoObject {
            return copy(
                startX = startX + dx,
                startY = startY + dy,
                endX = endX + dx,
                endY = endY + dy
            )
        }

        override fun transformedBy(matrix: Matrix): GeoObject {
            val start = mapPoint(matrix, startX, startY)
            val end = mapPoint(matrix, endX, endY)
            return copy(startX = start.x, startY = start.y, endX = end.x, endY = end.y)
        }
    }

    data class Circle(
        val centerX: Float,
        val centerY: Float,
        val radius: Float,
        val strokeWidth: Float = 4f,
        val color: Int = Color.BLACK,
        val alpha: Float = 1f,
        val fillColor: Int? = null,
        val fillAlpha: Float = 0f,
        val label: String? = null
    ) : GeoObject() {
        override fun anchors(): List<GeoObjectAnchor> {
            return listOf(
                GeoObjectAnchor(x = centerX, y = centerY, kind = GeoObjectAnchorKind.CENTER),
                GeoObjectAnchor(x = centerX + radius, y = centerY, kind = GeoObjectAnchorKind.RADIUS)
            )
        }

        override fun boundsOrNull(): RectF {
            val halfStroke = strokeWidth * 0.5f
            return RectF(
                centerX - radius - halfStroke,
                centerY - radius - halfStroke,
                centerX + radius + halfStroke,
                centerY + radius + halfStroke
            )
        }

        override fun measurements(): List<MathMeasurement> {
            val circumference = (2.0 * Math.PI * radius).toFloat()
            val area = (Math.PI * radius * radius).toFloat()
            val name = label?.takeIf { it.isNotBlank() } ?: "Circle"
            return listOf(
                MathMeasurement("$name.radius", radius, precision = 2),
                MathMeasurement("$name.diameter", radius * 2f, precision = 2),
                MathMeasurement("$name.circumference", circumference, precision = 2),
                MathMeasurement("$name.area", area, precision = 2)
            )
        }

        override fun translatedBy(dx: Float, dy: Float): GeoObject {
            return copy(centerX = centerX + dx, centerY = centerY + dy)
        }

        override fun transformedBy(matrix: Matrix): GeoObject {
            val center = mapPoint(matrix, centerX, centerY)
            val radiusPoint = mapPoint(matrix, centerX + radius, centerY)
            val mappedRadius = hypot(radiusPoint.x - center.x, radiusPoint.y - center.y).coerceAtLeast(0.001f)
            return copy(centerX = center.x, centerY = center.y, radius = mappedRadius)
        }
    }

    data class FunctionGraph(
        val expression: String,
        val variableName: String = "x",
        val strokeWidth: Float = 4f,
        val color: Int = Color.BLACK,
        val alpha: Float = 1f,
        val sampleSpacingPx: Float = 6f,
        val orientation: GraphOrientation = GraphOrientation.Y_OF_X,
        val domainStart: Float? = null,
        val domainEnd: Float? = null,
        val label: String? = null
    ) : GeoObject() {
        override fun measurements(): List<MathMeasurement> {
            val domainStartValue = domainStart
            val domainEndValue = domainEnd
            if (domainStartValue == null || domainEndValue == null) {
                return emptyList()
            }
            val name = label?.takeIf { it.isNotBlank() } ?: "Graph"
            return listOf(
                MathMeasurement("$name.domain", (domainEndValue - domainStartValue).absoluteValue(), precision = 2)
            )
        }

        override fun boundsOrNull(): RectF? = null

        override fun translatedBy(dx: Float, dy: Float): GeoObject = this

        override fun transformedBy(matrix: Matrix): GeoObject = this
    }
}

data class MathWidgetFramePositions(
    val topLeft: Offset,
    val topCenter: Offset,
    val topRight: Offset,
    val rightCenter: Offset,
    val bottomRight: Offset,
    val bottomCenter: Offset,
    val bottomLeft: Offset,
    val leftCenter: Offset,
    val rotation: Offset,
    val center: Offset
)

data class MathWidget(
    val id: Long = 0L,
    val geoObjects: List<GeoObject> = emptyList(),
    val bounds: RectF = RectF(),
    val contentViewport: RectF? = null,
    val transform: Matrix = Matrix(),
    val gridVisible: Boolean = true,
    val axisVisible: Boolean = true,
    val gridSpacingPx: Float = 48f,
    val gridSubdivisions: Int = 4,
    val backgroundColor: Int = Color.WHITE,
    val frameColor: Int = 0xFF90A4AE.toInt(),
    val gridColor: Int = 0xFFD7DCE1.toInt(),
    val axisColor: Int = Color.BLACK,
    val label: String? = null,
    val measurementDisplayMode: MathMeasurementDisplayMode = MathMeasurementDisplayMode.HOVER_TAP_ONLY,
    val showMeasurements: Boolean = true,
    val interactionMode: MathWidgetInteractionMode = MathWidgetInteractionMode.DIRECT,
    val dependency: MathWidgetDependencySpec? = null,
    val pageIndex: Int = 0,
    val notePageId: Long? = null,
    val storageRole: MathWidgetStorageRole = MathWidgetStorageRole.LEGACY,
    /** Note-level source workspace ownership. Null is retained only for obsolete snapshots. */
    val workspaceId: Long? = null,
    /** Stable workspace-page ownership. Null is retained only for obsolete snapshots. */
    val workspacePageId: Long? = null,
    val embedSourceWorkspacePageIndex: Int? = null,
    val embedSourceWidgetIds: List<Long> = emptyList(),
    val embedSourceMissing: Boolean = false,
) {
    fun isEmbedWidget(): Boolean {
        return storageRole == MathWidgetStorageRole.EMBED || interactionMode == MathWidgetInteractionMode.EMBED
    }

    fun supportsFrameEditing(): Boolean {
        return isEmbedWidget() || (interactionMode == MathWidgetInteractionMode.DIRECT && geoObjects.isEmpty())
    }

    fun supportsFrameRotation(): Boolean {
        return interactionMode == MathWidgetInteractionMode.DIRECT && geoObjects.isEmpty()
    }

    fun contentViewportOrDefault(): RectF {
        val viewport = contentViewport
        val viewportWidth = viewport?.let { it.right - it.left } ?: 0f
        val viewportHeight = viewport?.let { it.bottom - it.top } ?: 0f
        if (viewport != null && viewportWidth > 0f && viewportHeight > 0f) {
            return RectF(viewport)
        }

        val objectBounds = calculateMathWidgetBounds(geoObjects)
        val objectBoundsWidth = objectBounds?.let { it.right - it.left } ?: 0f
        val objectBoundsHeight = objectBounds?.let { it.bottom - it.top } ?: 0f
        if (objectBounds != null && objectBoundsWidth > 0f && objectBoundsHeight > 0f) {
            val padding = maxOf(32f, minOf(objectBoundsWidth, objectBoundsHeight) * 0.2f)
            return RectF(
                objectBounds.left - padding,
                objectBounds.top - padding,
                objectBounds.right + padding,
                objectBounds.bottom + padding
            )
        }

        val boundsWidth = bounds.right - bounds.left
        val boundsHeight = bounds.bottom - bounds.top
        if (boundsWidth > 0f && boundsHeight > 0f) {
            return RectF(
                -boundsWidth * 0.5f,
                -boundsHeight * 0.5f,
                boundsWidth * 0.5f,
                boundsHeight * 0.5f
            )
        }

        return RectF(-240f, -180f, 240f, 180f)
    }

    fun contentToDocumentMatrix(): Matrix {
        val viewport = contentViewportOrDefault()
        val currentBounds = bounds
        val viewportWidth = viewport.right - viewport.left
        val viewportHeight = viewport.bottom - viewport.top
        val boundsWidth = currentBounds.right - currentBounds.left
        val boundsHeight = currentBounds.bottom - currentBounds.top
        if (viewportWidth <= 0f || viewportHeight <= 0f || boundsWidth <= 0f || boundsHeight <= 0f) {
            return Matrix()
        }

        val matrix = Matrix().apply {
            if (isEmbedWidget()) {
                val scaleX = boundsWidth / viewportWidth
                val scaleY = boundsHeight / viewportHeight
                val mappedLeft = currentBounds.left - viewport.left * scaleX
                val mappedTop = currentBounds.bottom + viewport.top * scaleY
                setValues(
                    floatArrayOf(
                        scaleX, 0f, mappedLeft,
                        0f, -scaleY, mappedTop,
                        0f, 0f, 1f,
                    ),
                )
            } else {
                setRectToRect(viewport, currentBounds, Matrix.ScaleToFit.FILL)
            }
        }
        if (!transform.isIdentity) {
            matrix.postConcat(Matrix(transform))
        }
        return matrix
    }

    fun contentToDocumentScale(): Float {
        val viewport = contentViewportOrDefault()
        val viewportWidth = viewport.right - viewport.left
        val viewportHeight = viewport.bottom - viewport.top
        val boundsWidth = bounds.right - bounds.left
        val boundsHeight = bounds.bottom - bounds.top
        if (viewportWidth <= 0f || viewportHeight <= 0f || boundsWidth <= 0f || boundsHeight <= 0f) {
            return 1f
        }
        val scaleX = boundsWidth / viewportWidth
        val scaleY = boundsHeight / viewportHeight
        return minOf(scaleX, scaleY).coerceAtLeast(0.001f)
    }

    fun documentToContentMatrix(): Matrix {
        val inverse = Matrix()
        if (!contentToDocumentMatrix().invert(inverse)) {
            return Matrix()
        }
        return inverse
    }

    fun contentToDocument(point: Offset): Offset {
        val matrix = contentToDocumentMatrix()
        val values = floatArrayOf(point.x, point.y)
        matrix.mapPoints(values)
        return Offset(values[0], values[1])
    }

    fun documentToContent(point: Offset): Offset? {
        val matrix = documentToContentMatrix()
        val values = floatArrayOf(point.x, point.y)
        matrix.mapPoints(values)
        if (!values[0].isFinite() || !values[1].isFinite()) {
            return null
        }
        return Offset(values[0], values[1])
    }

    fun hitTestBody(point: Offset): Boolean {
        if (geoObjects.isNotEmpty()) {
            return false
        }
        return bounds.contains(point.x, point.y)
    }

    fun frameHandlePositions(rotationHandleOffset: Float): MathWidgetFramePositions {
        val left = bounds.left
        val top = bounds.top
        val right = bounds.right
        val bottom = bounds.bottom
        val centerX = bounds.centerX()
        val centerY = bounds.centerY()
        return MathWidgetFramePositions(
            topLeft = Offset(left, top),
            topCenter = Offset(centerX, top),
            topRight = Offset(right, top),
            rightCenter = Offset(right, centerY),
            bottomRight = Offset(right, bottom),
            bottomCenter = Offset(centerX, bottom),
            bottomLeft = Offset(left, bottom),
            leftCenter = Offset(left, centerY),
            rotation = Offset(centerX, top - rotationHandleOffset),
            center = Offset(centerX, centerY)
        )
    }

    fun hitTestFrameHandle(point: Offset, handleRadiusPx: Float, rotationHandleOffset: Float): MathWidgetFrameHandle {
        if (!supportsFrameEditing()) {
            return MathWidgetFrameHandle.NONE
        }
        val positions = frameHandlePositions(rotationHandleOffset)
        val embedWidget = isEmbedWidget()
        return when {
            supportsFrameRotation() && distance(point, positions.rotation) <= handleRadiusPx -> MathWidgetFrameHandle.ROTATE
            distance(point, positions.topLeft) <= handleRadiusPx -> MathWidgetFrameHandle.TOP_LEFT
            !embedWidget && distance(point, positions.topCenter) <= handleRadiusPx -> MathWidgetFrameHandle.TOP_CENTER
            distance(point, positions.topRight) <= handleRadiusPx -> MathWidgetFrameHandle.TOP_RIGHT
            !embedWidget && distance(point, positions.rightCenter) <= handleRadiusPx -> MathWidgetFrameHandle.RIGHT_CENTER
            distance(point, positions.bottomRight) <= handleRadiusPx -> MathWidgetFrameHandle.BOTTOM_RIGHT
            !embedWidget && distance(point, positions.bottomCenter) <= handleRadiusPx -> MathWidgetFrameHandle.BOTTOM_CENTER
            distance(point, positions.bottomLeft) <= handleRadiusPx -> MathWidgetFrameHandle.BOTTOM_LEFT
            !embedWidget && distance(point, positions.leftCenter) <= handleRadiusPx -> MathWidgetFrameHandle.LEFT_CENTER
            else -> MathWidgetFrameHandle.NONE
        }
    }

    fun hitTestKeyPoint(point: Offset, hitRadiusPx: Float): MathWidgetAnchorHit? {
        if (interactionMode != MathWidgetInteractionMode.DIRECT) {
            return null
        }
        geoObjects.forEachIndexed { objectIndex, geoObject ->
            if (geoObject is GeoObject.LineSegment) {
                return@forEachIndexed
            }
            geoObject.anchors().forEachIndexed { anchorIndex, anchor ->
                val documentAnchor = contentToDocument(Offset(anchor.x, anchor.y))
                if (distance(point, documentAnchor) <= hitRadiusPx) {
                    return MathWidgetAnchorHit(widgetId = id, objectIndex = objectIndex, anchorIndex = anchorIndex, anchor = anchor)
                }
            }
        }
        return null
    }

    fun hitTestPointObject(point: Offset, hitRadiusPx: Float): Boolean {
        if (isEmbedWidget()) {
            return false
        }
        geoObjects.forEach { geoObject ->
            if (geoObject is GeoObject.Point) {
                val documentPoint = contentToDocument(Offset(geoObject.x, geoObject.y))
                if (distance(point, documentPoint) <= hitRadiusPx) {
                    return true
                }
            }
        }
        return false
    }

    fun hitTestGeometry(point: Offset, hitRadiusPx: Float): MathWidgetPickTarget? {
        if (isEmbedWidget() && bounds.contains(point.x, point.y)) {
            return MathWidgetPickTarget.Widget(widgetId = id)
        }
        if (geoObjects.isEmpty()) {
            return if (hitTestBody(point)) {
                MathWidgetPickTarget.Widget(widgetId = id)
            } else {
                null
            }
        }

        geoObjects.indices.reversed().forEach { objectIndex ->
            when (val geoObject = geoObjects[objectIndex]) {
                is GeoObject.Point -> {
                    val documentPoint = contentToDocument(Offset(geoObject.x, geoObject.y))
                    if (distance(point, documentPoint) <= hitRadiusPx) {
                        return MathWidgetPickTarget.Widget(widgetId = id)
                    }
                }

                is GeoObject.LineSegment -> {
                    val lineStart = contentToDocument(Offset(geoObject.startX, geoObject.startY))
                    val lineEnd = contentToDocument(Offset(geoObject.endX, geoObject.endY))
                    val projected = projectPointToRepresentedLine(point, lineStart, lineEnd, geoObject.representation)
                    val lineLength = distance(lineStart, lineEnd)
                    val endpointGap = min(hitRadiusPx * 1.35f, lineLength * 0.4f)
                    val awayFromEndpoints =
                        lineLength <= 1e-4f ||
                            (distance(projected, lineStart) > endpointGap && distance(projected, lineEnd) > endpointGap)
                    if (awayFromEndpoints && distance(point, projected) <= hitRadiusPx) {
                        return MathWidgetPickTarget.PointOnLine(widgetId = id, lineIndex = objectIndex, projectedPoint = projected)
                    }
                }

                is GeoObject.Circle -> {
                    val center = contentToDocument(Offset(geoObject.centerX, geoObject.centerY))
                    val radiusPoint = contentToDocument(Offset(geoObject.centerX + geoObject.radius, geoObject.centerY))
                    val radius = distance(center, radiusPoint)
                    val distanceToCenter = distance(point, center)
                    val filled = geoObject.fillColor != null && geoObject.fillAlpha > 0f
                    if ((filled && distanceToCenter <= radius + hitRadiusPx) || abs(distanceToCenter - radius) <= hitRadiusPx) {
                        return MathWidgetPickTarget.Widget(widgetId = id)
                    }
                }

                is GeoObject.FunctionGraph -> {
                    val viewport = contentViewportOrDefault()
                    val sampledPoints = sampleGeoObject(geoObject, viewport = viewport, sampleCount = 128)
                    var previousPoint: Offset? = null
                    for (samplePoint in sampledPoints) {
                        val documentPoint = contentToDocument(samplePoint)
                        val previousDocumentPoint = previousPoint?.let { contentToDocument(it) }
                        if (previousDocumentPoint != null && previousDocumentPoint.x.isFinite() && previousDocumentPoint.y.isFinite() && documentPoint.x.isFinite() && documentPoint.y.isFinite()) {
                            if (distanceToSegment(point, previousDocumentPoint, documentPoint) <= hitRadiusPx) {
                                return MathWidgetPickTarget.Widget(widgetId = id)
                            }
                        }
                        previousPoint = samplePoint
                    }
                }
            }
        }

        return null
    }

    fun moveBy(dx: Float, dy: Float): MathWidget {
        val movedBounds = RectF(bounds).apply {
            offset(dx, dy)
        }
        return copy(bounds = movedBounds)
    }

    fun resizeTo(newBounds: RectF): MathWidget {
        return copy(
            bounds = RectF().apply {
                left = newBounds.left
                top = newBounds.top
                right = newBounds.right
                bottom = newBounds.bottom
            },
        )
    }

    fun withTransform(block: Matrix.() -> Unit): MathWidget {
        return copy(transform = Matrix(transform).apply(block))
    }

    fun transformedObjects(transformer: (GeoObject) -> GeoObject): MathWidget {
        return copy(geoObjects = geoObjects.map(transformer))
    }

    fun appendObject(geoObject: GeoObject, expandViewport: Boolean = true): MathWidget {
        val updatedObjects = geoObjects + geoObject
        val updatedViewport = if (expandViewport) {
            expandViewportFor(geoObject.boundsOrNull())
        } else {
            contentViewport?.let { RectF(it) }
        }
        return copy(geoObjects = updatedObjects, contentViewport = updatedViewport)
    }

    fun replaceObject(index: Int, geoObject: GeoObject, expandViewport: Boolean = true): MathWidget {
        if (index !in geoObjects.indices) {
            return this
        }
        val updatedObjects = geoObjects.toMutableList()
        updatedObjects[index] = geoObject
        val updatedViewport = if (expandViewport) {
            expandViewportFor(geoObject.boundsOrNull())
        } else {
            contentViewport?.let { RectF(it) }
        }
        return copy(geoObjects = updatedObjects, contentViewport = updatedViewport)
    }

    fun expandViewportFor(boundsToInclude: RectF?, paddingPx: Float = 32f): RectF? {
        val include = boundsToInclude ?: return contentViewport?.let { RectF(it) }
        val current = contentViewport?.let { RectF(it) } ?: RectF(include)
        current.union(include)
        current.inset(-paddingPx, -paddingPx)
        return current
    }

    fun fitFrameToContent(paddingPx: Float = 32f): MathWidget {
        val contentBounds = calculateMathWidgetBounds(geoObjects) ?: return this
        val expanded = RectF(contentBounds).apply {
            inset(-paddingPx, -paddingPx)
        }
        return copy(bounds = expanded)
    }

    fun fitViewportToContent(paddingPx: Float = 32f): MathWidget {
        val contentBounds = calculateMathWidgetBounds(geoObjects) ?: return this
        val expanded = RectF(contentBounds).apply {
            inset(-paddingPx, -paddingPx)
        }
        return copy(contentViewport = expanded)
    }

    fun measurements(): List<MathMeasurement> {
        val items = mutableListOf<MathMeasurement>()
        if (geoObjects.isEmpty() && bounds.width() > 0f && bounds.height() > 0f) {
            val frameName = label?.takeIf { it.isNotBlank() } ?: "Widget"
            items += MathMeasurement("$frameName.width", bounds.width(), precision = 2)
            items += MathMeasurement("$frameName.height", bounds.height(), precision = 2)
            items += MathMeasurement("$frameName.perimeter", 2f * (bounds.width() + bounds.height()), precision = 2)
            items += MathMeasurement("$frameName.area", bounds.width() * bounds.height(), precision = 2)
        }
        geoObjects.forEachIndexed { index, geoObject ->
            val prefix = geoObjectLabel(index, geoObject)
            geoObject.measurements().forEach { measurement ->
                items += measurement.copy(label = "$prefix.${measurement.label}")
            }
        }
        return items
    }

    private fun geoObjectLabel(index: Int, geoObject: GeoObject): String {
        val explicit = when (geoObject) {
            is GeoObject.Point -> geoObject.label
            is GeoObject.LineSegment -> geoObject.label
            is GeoObject.Circle -> geoObject.label
            is GeoObject.FunctionGraph -> geoObject.label
        }
        return explicit?.takeIf { it.isNotBlank() } ?: when (geoObject) {
            is GeoObject.Point -> "Point${index + 1}"
            is GeoObject.LineSegment -> "Line${index + 1}"
            is GeoObject.Circle -> "Circle${index + 1}"
            is GeoObject.FunctionGraph -> "Graph${index + 1}"
        }
    }
}

fun calculateMathWidgetBounds(objects: List<GeoObject>): RectF? {
    var mergedBounds: RectF? = null
    objects.forEach { geoObject ->
        val objectBounds = geoObject.boundsOrNull() ?: return@forEach
        val currentBounds = mergedBounds
        mergedBounds = if (currentBounds == null) {
            RectF(objectBounds)
        } else {
            currentBounds.apply { union(objectBounds) }
        }
    }
    return mergedBounds
}

fun distance(first: Offset, second: Offset): Float {
    return hypot(first.x - second.x, first.y - second.y)
}

fun mapPoint(matrix: Matrix, x: Float, y: Float): Offset {
    val values = floatArrayOf(x, y)
    matrix.mapPoints(values)
    return Offset(values[0], values[1])
}

fun RectF.expanded(paddingPx: Float): RectF {
    return RectF(
        left - paddingPx,
        top - paddingPx,
        right + paddingPx,
        bottom + paddingPx
    )
}

fun RectF.safeCenter(): Offset {
    return Offset(centerX(), centerY())
}

fun GeoObject.Point.constraintLineOrNull(): MathLine? {
    val startX = constraintLineStartX ?: return null
    val startY = constraintLineStartY ?: return null
    val endX = constraintLineEndX ?: return null
    val endY = constraintLineEndY ?: return null
    return MathLine(Offset(startX, startY), Offset(endX, endY))
}

fun GeoObject.asPreview(alphaScale: Float = 0.55f): GeoObject {
    val clampedScale = alphaScale.coerceIn(0.1f, 1f)
    return when (this) {
        is GeoObject.Point -> copy(alpha = (alpha * clampedScale).coerceIn(0.1f, 1f))
        is GeoObject.LineSegment -> copy(alpha = (alpha * clampedScale).coerceIn(0.1f, 1f))
        is GeoObject.Circle -> copy(
            alpha = (alpha * clampedScale).coerceIn(0.1f, 1f),
            fillAlpha = (fillAlpha * clampedScale).coerceIn(0f, 1f)
        )
        is GeoObject.FunctionGraph -> copy(alpha = (alpha * clampedScale).coerceIn(0.1f, 1f))
    }
}

fun MathWidget.asPreview(alphaScale: Float = 0.55f): MathWidget {
    val hasGeometry = geoObjects.isNotEmpty()
    val hasPoint = geoObjects.any { it is GeoObject.Point }
    val hasLine = geoObjects.any { it is GeoObject.LineSegment }
    val hasCircle = geoObjects.any { it is GeoObject.Circle }
    val hasFunction = geoObjects.any { it is GeoObject.FunctionGraph }
    return copy(
        geoObjects = geoObjects.map { it.asPreview(alphaScale) },
        backgroundColor = if (hasGeometry) android.graphics.Color.TRANSPARENT else backgroundColor,
        gridVisible = if (hasGeometry) false else gridVisible,
        axisVisible = if (hasGeometry) false else axisVisible,
        interactionMode = if (hasGeometry) MathWidgetInteractionMode.FUNCTION else interactionMode,
        measurementDisplayMode = if (hasPoint || hasLine || hasCircle || hasFunction) measurementDisplayMode else MathMeasurementDisplayMode.OFF,
        showMeasurements = false
    )
}

fun MathMeasurementDisplayMode.shouldShowMeasurements(selected: Boolean): Boolean {
    return when (this) {
        MathMeasurementDisplayMode.ALWAYS_ON -> true
        MathMeasurementDisplayMode.HOVER_TAP_ONLY -> selected
        MathMeasurementDisplayMode.OFF -> false
    }
}

fun MathMeasurementDisplayMode.shouldShowPointCoordinates(selected: Boolean): Boolean {
    return shouldShowMeasurements(selected)
}

fun MathWidget.contentToDocument(pointX: Float, pointY: Float): Offset {
    return contentToDocument(Offset(pointX, pointY))
}

fun MathWidget.documentToContentOrNull(point: Offset): Offset? {
    return documentToContent(point)
}

fun MathWidget.frameHandleNames(): List<MathWidgetFrameHandle> {
    return listOf(
        MathWidgetFrameHandle.TOP_LEFT,
        MathWidgetFrameHandle.TOP_CENTER,
        MathWidgetFrameHandle.TOP_RIGHT,
        MathWidgetFrameHandle.RIGHT_CENTER,
        MathWidgetFrameHandle.BOTTOM_RIGHT,
        MathWidgetFrameHandle.BOTTOM_CENTER,
        MathWidgetFrameHandle.BOTTOM_LEFT,
        MathWidgetFrameHandle.LEFT_CENTER,
        MathWidgetFrameHandle.ROTATE
    )
}

fun MathWidget.bodyRenderCacheKey(renderScale: Float, densityDpi: Int): String {
    val transformValues = FloatArray(9)
    transform.getValues(transformValues)
    return buildString(256) {
        append(id)
        append('|')
        append(renderScale)
        append('|')
        append(densityDpi)
        append('|')
        append(bounds.cacheKey())
        append('|')
        append(contentViewport?.cacheKey() ?: "null")
        append('|')
        append(gridVisible)
        append('|')
        append(axisVisible)
        append('|')
        append(gridSpacingPx)
        append('|')
        append(gridSubdivisions)
        append('|')
        append(backgroundColor)
        append('|')
        append(frameColor)
        append('|')
        append(gridColor)
        append('|')
        append(axisColor)
        append('|')
        append(embedSourceMissing)
        append('|')
        append(bodyRenderContentVersion())
        append('|')
        transformValues.forEachIndexed { index, value ->
            if (index > 0) {
                append(',')
            }
            append(value.cacheToken())
        }
    }
}

fun MathWidget.bodyRenderContentVersion(): Int {
    return buildString(192) {
        append(gridVisible)
        append('|')
        append(axisVisible)
        append('|')
        append(gridSpacingPx.cacheToken())
        append('|')
        append(gridSubdivisions)
        append('|')
        append(backgroundColor)
        append('|')
        append(frameColor)
        append('|')
        append(gridColor)
        append('|')
        append(axisColor)
        append('|')
        append(embedSourceMissing)
        append('|')
        geoObjects.forEach { geoObject ->
            append(geoObject.hashCode())
            append(';')
        }
    }.hashCode()
}

private fun RectF.cacheKey(): String {
    return buildString(64) {
        append(left.cacheToken())
        append(',')
        append(top.cacheToken())
        append(',')
        append(right.cacheToken())
        append(',')
        append(bottom.cacheToken())
    }
}

private fun Float.cacheToken(): Int {
    return (this * 100f).roundToInt()
}

private fun Float.absoluteValue(): Float {
    return abs(this)
}

private fun projectPointToSegment(point: Offset, start: Offset, end: Offset): Offset {
    return projectPointToRepresentedLine(point, start, end, LineRepresentation.SEGMENT)
}

private fun projectPointToRepresentedLine(
    point: Offset,
    start: Offset,
    end: Offset,
    representation: LineRepresentation
): Offset {
    val lineVector = Offset(end.x - start.x, end.y - start.y)
    val lengthSquared = lineVector.x * lineVector.x + lineVector.y * lineVector.y
    if (lengthSquared <= 1e-4f) {
        return start
    }

    val pointVector = Offset(point.x - start.x, point.y - start.y)
    val t = ((pointVector.x * lineVector.x) + (pointVector.y * lineVector.y)) / lengthSquared
    val clampedT = when (representation) {
        LineRepresentation.SEGMENT -> t.coerceIn(0f, 1f)
        LineRepresentation.RAY -> t.coerceAtLeast(0f)
        LineRepresentation.LINE -> t
    }
    return Offset(
        x = start.x + lineVector.x * clampedT,
        y = start.y + lineVector.y * clampedT
    )
}

private fun distanceToSegment(point: Offset, start: Offset, end: Offset): Float {
    val projected = projectPointToSegment(point, start, end)
    return distance(point, projected)
}

private fun representedLineEndpoints(
    start: Offset,
    end: Offset,
    representation: LineRepresentation,
    extension: Float
): Pair<Offset, Offset> {
    if (representation == LineRepresentation.SEGMENT) {
        return start to end
    }

    val dx = end.x - start.x
    val dy = end.y - start.y
    val length = hypot(dx, dy)
    if (length <= 1e-4f) {
        return start to end
    }

    val direction = Offset(dx / length, dy / length)
    return when (representation) {
        LineRepresentation.SEGMENT -> start to end
        LineRepresentation.RAY -> start to Offset(
            x = start.x + direction.x * extension,
            y = start.y + direction.y * extension
        )
        LineRepresentation.LINE -> Offset(
            x = start.x - direction.x * extension,
            y = start.y - direction.y * extension
        ) to Offset(
            x = start.x + direction.x * extension,
            y = start.y + direction.y * extension
        )
    }
}
