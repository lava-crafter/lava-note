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

data class MathPoint(
    val x: Double,
    val y: Double,
) {
    fun toOffset(): Offset = Offset(x.toFloat(), y.toFloat())

    fun isFinite(): Boolean = x.isFinite() && y.isFinite()

    fun distanceTo(other: MathPoint): Double = hypot(x - other.x, y - other.y)

    companion object {
        fun from(offset: Offset): MathPoint = MathPoint(offset.x.toDouble(), offset.y.toDouble())
    }
}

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
    val x: Double,
    val y: Double,
    val kind: GeoObjectAnchorKind = GeoObjectAnchorKind.GENERIC
) {
    fun toMathPoint(): MathPoint = MathPoint(x, y)
    fun toOffset(): Offset = Offset(x.toFloat(), y.toFloat())
}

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
        val projectedPoint: MathPoint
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
    val value: Double,
    val unit: String = "",
    /** Typeset exact value from the math plugin, shown instead of the decimal when present. */
    val exactText: String? = null,
    /** Core computed this value but only approximately; the decimal is then marked. */
    val approximate: Boolean = false,
) {
    fun formattedValue(decimalPlaces: Int = DEFAULT_MATH_DECIMAL_PLACES): String {
        val formatted = exactText ?: approximateLabelText(value, decimalPlaces, approximate)
        return if (unit.isBlank()) formatted else "$formatted $unit"
    }
}

sealed class GeoObject {
    open val metadata: MathObjectMetadata? get() = null
    open fun anchors(): List<GeoObjectAnchor> = emptyList()

    open fun boundsOrNull(): RectF? = null

    open fun measurements(): List<MathMeasurement> = emptyList()

    open fun translatedBy(dx: Float, dy: Float): GeoObject = this

    open fun transformedBy(matrix: Matrix): GeoObject = this

    data class Point(
        val x: Double,
        val y: Double,
        val radius: Float = 10f,
        val color: Int = Color.BLACK,
        val alpha: Float = 1f,
        val label: String? = null,
        val constraintLineWidgetId: Long? = null,
        val constraintLineIndex: Int? = null,
        val constraintLineStartX: Double? = null,
        val constraintLineStartY: Double? = null,
        val constraintLineEndX: Double? = null,
        val constraintLineEndY: Double? = null,
        override val metadata: MathObjectMetadata? = null,
    ) : GeoObject() {
        override fun anchors(): List<GeoObjectAnchor> {
            return listOf(GeoObjectAnchor(x = x, y = y, kind = GeoObjectAnchorKind.CENTER))
        }

        override fun boundsOrNull(): RectF {
            return RectF(
                x.toFloat() - radius,
                y.toFloat() - radius,
                x.toFloat() + radius,
                y.toFloat() + radius,
            )
        }

        override fun measurements(): List<MathMeasurement> {
            val name = label?.takeIf { it.isNotBlank() } ?: "Point"
            return listOf(
                MathMeasurement("$name.x", x),
                MathMeasurement("$name.y", y)
            )
        }

        override fun translatedBy(dx: Float, dy: Float): GeoObject {
            return copy(
                x = x + dx,
                y = y + dy,
                constraintLineStartX = constraintLineStartX?.plus(dx),
                constraintLineStartY = constraintLineStartY?.plus(dy),
                constraintLineEndX = constraintLineEndX?.plus(dx),
                constraintLineEndY = constraintLineEndY?.plus(dy),
            )
        }

        override fun transformedBy(matrix: Matrix): GeoObject {
            val mappedCenter = mapPoint(matrix, x.toFloat(), y.toFloat())
            val mappedRadius = mapPoint(matrix, x.toFloat() + radius, y.toFloat())
            val newRadius = hypot(mappedRadius.x - mappedCenter.x, mappedRadius.y - mappedCenter.y).coerceAtLeast(0.001f)
            val mappedConstraintStart = if (constraintLineStartX != null && constraintLineStartY != null) {
                mapPoint(matrix, constraintLineStartX.toFloat(), constraintLineStartY.toFloat())
            } else {
                null
            }
            val mappedConstraintEnd = if (constraintLineEndX != null && constraintLineEndY != null) {
                mapPoint(matrix, constraintLineEndX.toFloat(), constraintLineEndY.toFloat())
            } else {
                null
            }
            return copy(
                x = mappedCenter.x.toDouble(),
                y = mappedCenter.y.toDouble(),
                radius = newRadius,
                constraintLineStartX = mappedConstraintStart?.x?.toDouble(),
                constraintLineStartY = mappedConstraintStart?.y?.toDouble(),
                constraintLineEndX = mappedConstraintEnd?.x?.toDouble(),
                constraintLineEndY = mappedConstraintEnd?.y?.toDouble(),
            )
        }
    }

    data class LineSegment(
        val startX: Double,
        val startY: Double,
        val endX: Double,
        val endY: Double,
        val strokeWidth: Float = 4f,
        val color: Int = Color.BLACK,
        val alpha: Float = 1f,
        val representation: LineRepresentation = LineRepresentation.SEGMENT,
        val label: String? = null,
        override val metadata: MathObjectMetadata? = null,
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
                start = Offset(startX.toFloat(), startY.toFloat()),
                end = Offset(endX.toFloat(), endY.toFloat()),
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
            val angle = Math.toDegrees(atan2(deltaY, deltaX))
            val name = label?.takeIf { it.isNotBlank() } ?: when (representation) {
                LineRepresentation.SEGMENT -> "Segment"
                LineRepresentation.LINE -> "Line"
                LineRepresentation.RAY -> "Ray"
            }
            // P7-C2: a tangent to a function also measures its slope (exact when the plugin gave it).
            val slope = if (isFunctionTangent) functionTangentSlope() else null
            return listOfNotNull(
                MathMeasurement("$name.length", length),
                MathMeasurement("$name.angle", angle, unit = "°"),
                slope?.let { MathMeasurement("$name.$FUNCTION_TANGENT_SLOPE_KEY", it) },
            )
        }

        override fun translatedBy(dx: Float, dy: Float): GeoObject {
            return copy(
                startX = startX + dx,
                startY = startY + dy,
                endX = endX + dx,
                endY = endY + dy,
            )
        }

        override fun transformedBy(matrix: Matrix): GeoObject {
            val start = mapPoint(matrix, startX.toFloat(), startY.toFloat())
            val end = mapPoint(matrix, endX.toFloat(), endY.toFloat())
            return copy(
                startX = start.x.toDouble(),
                startY = start.y.toDouble(),
                endX = end.x.toDouble(),
                endY = end.y.toDouble(),
            )
        }
    }

    data class Circle(
        val centerX: Double,
        val centerY: Double,
        val radius: Double,
        val strokeWidth: Float = 4f,
        val color: Int = Color.BLACK,
        val alpha: Float = 1f,
        val fillColor: Int? = null,
        val fillAlpha: Float = 0f,
        val label: String? = null,
        override val metadata: MathObjectMetadata? = null,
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
                (centerX - radius).toFloat() - halfStroke,
                (centerY - radius).toFloat() - halfStroke,
                (centerX + radius).toFloat() + halfStroke,
                (centerY + radius).toFloat() + halfStroke,
            )
        }

        override fun measurements(): List<MathMeasurement> {
            val circumference = 2.0 * Math.PI * radius
            val area = Math.PI * radius * radius
            val name = label?.takeIf { it.isNotBlank() } ?: "Circle"
            return listOf(
                MathMeasurement("$name.radius", radius),
                MathMeasurement("$name.diameter", radius * 2.0),
                MathMeasurement("$name.circumference", circumference),
                MathMeasurement("$name.area", area)
            )
        }

        override fun translatedBy(dx: Float, dy: Float): GeoObject {
            return copy(
                centerX = centerX + dx,
                centerY = centerY + dy,
            )
        }

        override fun transformedBy(matrix: Matrix): GeoObject {
            val center = mapPoint(matrix, centerX.toFloat(), centerY.toFloat())
            val radiusPoint = mapPoint(matrix, (centerX + radius).toFloat(), centerY.toFloat())
            val mappedRadius = hypot(radiusPoint.x - center.x, radiusPoint.y - center.y).coerceAtLeast(0.001f)
            return copy(
                centerX = center.x.toDouble(),
                centerY = center.y.toDouble(),
                radius = mappedRadius.toDouble(),
            )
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
        val domainStart: Double? = null,
        val domainEnd: Double? = null,
        val label: String? = null,
        val rawInput: String? = null,
        override val metadata: MathObjectMetadata? = null,
    ) : GeoObject() {
        override fun measurements(): List<MathMeasurement> {
            if (domainStart == null || domainEnd == null) {
                return emptyList()
            }
            val name = label?.takeIf { it.isNotBlank() } ?: "Graph"
            return listOf(
                MathMeasurement("$name.domain", kotlin.math.abs(domainEnd - domainStart))
            )
        }

        override fun boundsOrNull(): RectF? = null

        override fun translatedBy(dx: Float, dy: Float): GeoObject = this

        override fun transformedBy(matrix: Matrix): GeoObject = this
    }

    /**
     * P7-B4: a parametric `(x(t), y(t))`, polar `r = f(θ)` or implicit `F(x, y) = G(x, y)` curve. The raw
     * text is the only mathematical source; [kind] is the math plugin's reading of it (math2/7), kept so
     * the editor shows the right range fields without asking the plugin. The parameter range applies to
     * parametric and polar curves; its typed text is kept for editing. Geometry is prepared per view by
     * the plugin and never stored.
     */
    data class Curve(
        val rawInput: String,
        val kind: MathCurveKind,
        val parameterStart: MathScalarInput = DefaultCurveStart,
        val parameterEnd: MathScalarInput = DefaultCurveEnd,
        val strokeWidth: Float = 4f,
        val color: Int = Color.BLACK,
        val alpha: Float = 1f,
        val label: String? = null,
        override val metadata: MathObjectMetadata? = null,
    ) : GeoObject() {
        init {
            require(rawInput.isNotBlank())
            require(kind == MathCurveKind.IMPLICIT || validCurveRange(parameterStart.projection, parameterEnd.projection)) { "Invalid curve range" }
        }
    }
}

/** P7-C1: why a construction is undefined. */
@kotlinx.serialization.Serializable
enum class MathUndefinedReason {
    /** The construction exists but has no result (e.g. the line no longer meets the circle). */
    NO_RESULT,
    /** An object it is built from was deleted. */
    SOURCE_MISSING,
    /** An object it is built from is itself undefined. */
    SOURCE_UNDEFINED,
    /** Its dependencies form a cycle (only from stored data; the editor cannot make one). */
    CYCLE,
}

/** P7-B4: the curve kinds the math plugin recognizes (math2/7), with the parameter each one takes. */
enum class MathCurveKind(val parameter: String) { PARAMETRIC("t"), POLAR("θ"), IMPLICIT("") }

val DefaultCurveStart = MathScalarInput("0", 0.0)
val DefaultCurveEnd = MathScalarInput("2\\pi", 2 * Math.PI)

/** The range the curve contract accepts (CurveResult.validateRequest): ordered and within ±1e6. */
fun validCurveRange(start: Double, end: Double): Boolean =
    start.isFinite() && end.isFinite() && start < end && kotlin.math.abs(start) <= 1e6 && kotlin.math.abs(end) <= 1e6

/** Function graphs and curves: drawn from geometry the math plugin prepares for the view. */
fun GeoObject.isPlotted(): Boolean = this is GeoObject.FunctionGraph || this is GeoObject.Curve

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

data class MathEmbedDisplaySource(
    val widgetId: Long,
    val geoObjects: List<GeoObject>,
    val measurementDisplayMode: MathMeasurementDisplayMode,
    val showMeasurements: Boolean,
    val label: String? = null,
    val dependency: MathWidgetDependencySpec? = null,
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
    val rotationDegrees: Float = 0f,
    val embedDisplaySources: List<MathEmbedDisplaySource> = emptyList(),
    /** P7-B2: an embed's source page coordinate system, resolved at load like its content; never saved with the embed. */
    val embedCoordinates: MathCoordinateSettings? = null,
    /** P7-B2: the embed's source page exists (resolved at load); an existing empty page is not a missing source. */
    val embedSourcePageExists: Boolean = false,
    /**
     * P7-C1: the construction has no result now (saved with the source). The widget keeps its last
     * geometry but is not drawn, hit or used as a source; a later rebuild that succeeds restores it.
     */
    val undefinedReason: MathUndefinedReason? = null,
    /** P7-C1: the last rebuild timed out or the plugin was unreachable; the last result is shown faded (not saved). */
    val outdated: Boolean = false,
) {
    val isDefined: Boolean get() = undefinedReason == null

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
        if (rotationDegrees != 0f) {
            matrix.postRotate(rotationDegrees, currentBounds.centerX(), currentBounds.centerY())
        }
        return matrix
    }

    fun documentBounds(): RectF {
        val result = RectF(bounds)
        if (rotationDegrees != 0f) {
            Matrix().apply {
                postRotate(rotationDegrees, bounds.centerX(), bounds.centerY())
            }.mapRect(result)
        }
        return result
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

    fun contentToDocument(point: MathPoint): MathPoint {
        val values = FloatArray(9)
        contentToDocumentMatrix().getValues(values)
        val denominator = values[Matrix.MPERSP_0].toDouble() * point.x +
            values[Matrix.MPERSP_1].toDouble() * point.y +
            values[Matrix.MPERSP_2].toDouble()
        if (!denominator.isFinite() || denominator == 0.0) return point
        return MathPoint(
            x = (values[Matrix.MSCALE_X].toDouble() * point.x +
                values[Matrix.MSKEW_X].toDouble() * point.y +
                values[Matrix.MTRANS_X].toDouble()) / denominator,
            y = (values[Matrix.MSKEW_Y].toDouble() * point.x +
                values[Matrix.MSCALE_Y].toDouble() * point.y +
                values[Matrix.MTRANS_Y].toDouble()) / denominator,
        )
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
        val framePoint = documentToFrame(point)
        return bounds.contains(framePoint.x, framePoint.y)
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
        if (!supportsFrameEditing() || !isDefined) {
            return MathWidgetFrameHandle.NONE
        }
        val positions = frameHandlePositions(rotationHandleOffset)
        val framePoint = documentToFrame(point)
        val embedWidget = isEmbedWidget()
        return when {
            supportsFrameRotation() && distance(framePoint, positions.rotation) <= handleRadiusPx -> MathWidgetFrameHandle.ROTATE
            distance(framePoint, positions.topLeft) <= handleRadiusPx -> MathWidgetFrameHandle.TOP_LEFT
            !embedWidget && distance(framePoint, positions.topCenter) <= handleRadiusPx -> MathWidgetFrameHandle.TOP_CENTER
            distance(framePoint, positions.topRight) <= handleRadiusPx -> MathWidgetFrameHandle.TOP_RIGHT
            !embedWidget && distance(framePoint, positions.rightCenter) <= handleRadiusPx -> MathWidgetFrameHandle.RIGHT_CENTER
            distance(framePoint, positions.bottomRight) <= handleRadiusPx -> MathWidgetFrameHandle.BOTTOM_RIGHT
            !embedWidget && distance(framePoint, positions.bottomCenter) <= handleRadiusPx -> MathWidgetFrameHandle.BOTTOM_CENTER
            distance(framePoint, positions.bottomLeft) <= handleRadiusPx -> MathWidgetFrameHandle.BOTTOM_LEFT
            !embedWidget && distance(framePoint, positions.leftCenter) <= handleRadiusPx -> MathWidgetFrameHandle.LEFT_CENTER
            else -> MathWidgetFrameHandle.NONE
        }
    }

    fun hitTestKeyPoint(point: Offset, hitRadiusPx: Float): MathWidgetAnchorHit? {
        if (interactionMode != MathWidgetInteractionMode.DIRECT || !isDefined) {
            return null
        }
        geoObjects.forEachIndexed { objectIndex, geoObject ->
            if (geoObject is GeoObject.LineSegment) {
                return@forEachIndexed
            }
            geoObject.anchors().forEachIndexed { anchorIndex, anchor ->
                val documentAnchor = contentToDocument(anchor.toMathPoint()).toOffset()
                if (distance(point, documentAnchor) <= hitRadiusPx) {
                    return MathWidgetAnchorHit(widgetId = id, objectIndex = objectIndex, anchorIndex = anchorIndex, anchor = anchor)
                }
            }
        }
        return null
    }

    /** Distance to this widget's nearest point object within [hitRadiusPx], or null. */
    fun pointObjectDistance(point: Offset, hitRadiusPx: Float): Float? {
        if (isEmbedWidget() || !isDefined) return null
        return geoObjects.filterIsInstance<GeoObject.Point>()
            .map { distance(point, contentToDocument(MathPoint(it.x, it.y).toOffset())) }
            .filter { it <= hitRadiusPx }.minOrNull()
    }

    fun hitTestPointObject(point: Offset, hitRadiusPx: Float): Boolean {
        if (isEmbedWidget() || !isDefined) {
            return false
        }
        geoObjects.forEach { geoObject ->
            if (geoObject is GeoObject.Point) {
                val documentPoint = contentToDocument(MathPoint(geoObject.x, geoObject.y).toOffset())
                if (distance(point, documentPoint) <= hitRadiusPx) {
                    return true
                }
            }
        }
        return false
    }

    fun hitTestGeometry(point: Offset, hitRadiusPx: Float, functions: MathPreparedFunctions? = null): MathWidgetPickTarget? {
        if (!isDefined) return null
        val framePoint = documentToFrame(point)
        if (isEmbedWidget() && bounds.contains(framePoint.x, framePoint.y)) {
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
                    val documentPoint = contentToDocument(MathPoint(geoObject.x, geoObject.y).toOffset())
                    if (distance(point, documentPoint) <= hitRadiusPx) {
                        return MathWidgetPickTarget.Widget(widgetId = id)
                    }
                }

                is GeoObject.LineSegment -> {
                    val lineStart = contentToDocument(MathPoint(geoObject.startX, geoObject.startY))
                    val lineEnd = contentToDocument(MathPoint(geoObject.endX, geoObject.endY))
                    val projectedPoint = projectPointToRepresentedLine(
                        MathPoint.from(point),
                        lineStart,
                        lineEnd,
                        geoObject.representation,
                    )
                    val lineStartOffset = lineStart.toOffset()
                    val lineEndOffset = lineEnd.toOffset()
                    val projected = projectedPoint.toOffset()
                    val lineLength = distance(lineStartOffset, lineEndOffset)
                    val endpointGap = min(hitRadiusPx * 1.35f, lineLength * 0.4f)
                    val awayFromEndpoints =
                        lineLength <= 1e-4f ||
                            (distance(projected, lineStartOffset) > endpointGap && distance(projected, lineEndOffset) > endpointGap)
                    if (awayFromEndpoints && distance(point, projected) <= hitRadiusPx) {
                        return MathWidgetPickTarget.PointOnLine(widgetId = id, lineIndex = objectIndex, projectedPoint = projectedPoint)
                    }
                }

                is GeoObject.Circle -> {
                    val center = contentToDocument(MathPoint(geoObject.centerX, geoObject.centerY).toOffset())
                    val radiusPoint = contentToDocument(MathPoint(geoObject.centerX + geoObject.radius, geoObject.centerY).toOffset())
                    val radius = distance(center, radiusPoint)
                    val distanceToCenter = distance(point, center)
                    val filled = geoObject.fillColor != null && geoObject.fillAlpha > 0f
                    if ((filled && distanceToCenter <= radius + hitRadiusPx) || abs(distanceToCenter - radius) <= hitRadiusPx) {
                        return MathWidgetPickTarget.Widget(widgetId = id)
                    }
                }

                is GeoObject.FunctionGraph, is GeoObject.Curve -> {
                    if (functions?.hitTest(this, geoObject, point, hitRadiusPx) == true) {
                        return MathWidgetPickTarget.Widget(widgetId = id)
                    }
                }
            }
        }

        return null
    }

    private fun documentToFrame(point: Offset): Offset {
        if (rotationDegrees == 0f) return point
        val values = floatArrayOf(point.x, point.y)
        Matrix().apply {
            postRotate(-rotationDegrees, bounds.centerX(), bounds.centerY())
        }.mapPoints(values)
        return Offset(values[0], values[1])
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

    fun appendObject(geoObject: GeoObject, expandViewport: Boolean = true): MathWidget {
        val updatedObjects = geoObjects + geoObject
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
            items += MathMeasurement("$frameName.width", bounds.width().toDouble())
            items += MathMeasurement("$frameName.height", bounds.height().toDouble())
            items += MathMeasurement("$frameName.perimeter", 2.0 * (bounds.width() + bounds.height()))
            items += MathMeasurement("$frameName.area", bounds.width().toDouble() * bounds.height())
        }
        geoObjects.forEachIndexed { index, geoObject ->
            val prefix = geoObjectLabel(index, geoObject)
            geoObject.measurements().forEach { measurement ->
                val known = geoObject.exactValue(measurement.label.substringAfterLast('.'))
                val exact = known?.exactDisplayText()
                items += measurement.copy(label = "$prefix.${measurement.label}", exactText = exact, approximate = known != null && exact == null)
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
            is GeoObject.Curve -> geoObject.label
        }
        return explicit?.takeIf { it.isNotBlank() } ?: when (geoObject) {
            is GeoObject.Point -> "Point${index + 1}"
            is GeoObject.LineSegment -> "Line${index + 1}"
            is GeoObject.Circle -> "Circle${index + 1}"
            is GeoObject.FunctionGraph -> "Graph${index + 1}"
            is GeoObject.Curve -> "Curve${index + 1}"
        }
    }
}

fun MathWidget.measurementDisplayWidgets(): List<MathWidget> {
    if (!isEmbedWidget() || embedDisplaySources.isEmpty()) {
        return listOf(this)
    }
    return embedDisplaySources.map { source ->
        copy(
            geoObjects = source.geoObjects,
            measurementDisplayMode = source.measurementDisplayMode,
            showMeasurements = source.showMeasurements,
            label = source.label,
            dependency = source.dependency,
            embedDisplaySources = emptyList(),
        )
    }
}

internal fun MathWidget.rendersFunctionOutsideBounds(): Boolean {
    val rendersBeyondStoredBounds = geoObjects.any { geoObject ->
        geoObject.isPlotted() ||
            (geoObject is GeoObject.LineSegment && geoObject.representation != LineRepresentation.SEGMENT)
    }
    return rendersBeyondStoredBounds &&
        backgroundColor == Color.TRANSPARENT &&
        !gridVisible &&
        !axisVisible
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
    return MathLine(MathPoint(startX, startY), MathPoint(endX, endY))
}

fun MathWidget.firstPointDocumentMathPointOrNull(): MathPoint? {
    val point = geoObjects.firstOrNull { it is GeoObject.Point } as? GeoObject.Point ?: return null
    return contentToDocument(MathPoint(point.x, point.y))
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
        is GeoObject.Curve -> copy(alpha = (alpha * clampedScale).coerceIn(0.1f, 1f))
    }
}

fun MathWidget.asPreview(alphaScale: Float = 0.55f): MathWidget {
    val hasGeometry = geoObjects.isNotEmpty()
    val hasPoint = geoObjects.any { it is GeoObject.Point }
    val hasLine = geoObjects.any { it is GeoObject.LineSegment }
    val hasCircle = geoObjects.any { it is GeoObject.Circle }
    val hasFunction = geoObjects.any { it.isPlotted() }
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

private fun projectPointToRepresentedLine(
    point: MathPoint,
    start: MathPoint,
    end: MathPoint,
    representation: LineRepresentation,
): MathPoint {
    val lineVector = MathPoint(end.x - start.x, end.y - start.y)
    val lengthSquared = lineVector.x * lineVector.x + lineVector.y * lineVector.y
    if (lengthSquared <= 1e-8) return start

    val pointVector = MathPoint(point.x - start.x, point.y - start.y)
    val t = (pointVector.x * lineVector.x + pointVector.y * lineVector.y) / lengthSquared
    val clampedT = when (representation) {
        LineRepresentation.SEGMENT -> t.coerceIn(0.0, 1.0)
        LineRepresentation.RAY -> t.coerceAtLeast(0.0)
        LineRepresentation.LINE -> t
    }
    return MathPoint(
        x = start.x + lineVector.x * clampedT,
        y = start.y + lineVector.y * clampedT,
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
