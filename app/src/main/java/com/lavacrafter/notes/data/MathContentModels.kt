// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.graphics.Matrix
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.GraphOrientation
import com.lavacrafter.notes.math.LineRepresentation
import com.lavacrafter.notes.math.MathMeasurementDisplayMode
import com.lavacrafter.notes.math.MathCircleDefinitionMode
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.math.MathLineDefinitionMode
import com.lavacrafter.notes.math.MathPointDefinitionMode
import com.lavacrafter.notes.math.MathWidgetDependencySpec
import com.lavacrafter.notes.math.MathWidgetInteractionMode
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathPagePlacement
import com.lavacrafter.notes.math.boundsOnPageOrNull
import kotlinx.serialization.Serializable

@Serializable
data class MathSnapshot(
    val version: Int = 7,
    // Keep this field position stable so the snapshot remains decodable by the existing serializer.
    val widgets: List<MathWidgetData> = emptyList(),
    val workspaces: List<MathWorkspaceData> = emptyList(),
    val workspacePages: List<MathWorkspacePageData> = emptyList(),
    /** Next workspace and workspace-page IDs; zero means "max + 1", as before these fields. */
    val nextWorkspaceId: Long = 0L,
    val nextWorkspacePageId: Long = 0L,
    // Math plugin migration (v8+). After main's fields: kotlinx ProtoBuf numbers fields by position, and
    // files written by main already use positions 5-6 for the next-id fields.
    val sourceId: String = "",
    val sourceRevision: Long = 0,
    val legacySourceSha256: String = "",
)

@Serializable
data class MathWorkspaceData(
    val workspaceId: Long,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
    val orderIndex: Int,
    val icon: String? = null,
    val color: String? = null,
    val lastOpenedWorkspacePageId: Long? = null,
)

@Serializable
data class MathWorkspacePageData(
    val workspacePageId: Long,
    val workspaceId: Long,
    val orderIndex: Int,
    val name: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val pageSize: PageSizeData? = null,
    val background: PageBackgroundData? = null,
    /** The page's coordinate system; null is the default (rectangular, automatic steps). Last field (ProtoBuf numbering). */
    val coordinates: com.lavacrafter.notes.math.MathCoordinateSettings? = null,
)

data class MathWorkspaceDeleteResult(
    val deleted: Boolean,
    val referenceCount: Int = 0,
    val requiresConfirmation: Boolean = false,
)

@Serializable
data class MathWidgetData(
    val id: Long = 0L,
    val bounds: RectSnapshot,
    val contentViewport: RectSnapshot? = null,
    val transform: MatrixSnapshot = MatrixSnapshot.identity(),
    val geoObjects: List<MathGeoObjectData> = emptyList(),
    val gridVisible: Boolean = true,
    val axisVisible: Boolean = true,
    val gridSpacingPx: Float = 48f,
    val gridSubdivisions: Int = 4,
    val backgroundColor: Int = android.graphics.Color.WHITE,
    val frameColor: Int = 0xFF90A4AE.toInt(),
    val gridColor: Int = 0xFFD7DCE1.toInt(),
    val axisColor: Int = android.graphics.Color.BLACK,
    val label: String? = null,
    val showMeasurements: Boolean = true,
    val measurementDisplayMode: MathMeasurementDisplayMode = MathMeasurementDisplayMode.HOVER_TAP_ONLY,
    val interactionMode: MathWidgetInteractionMode = MathWidgetInteractionMode.DIRECT,
    val dependency: LegacyMathWidgetDependencySpec? = null,
    val pageIndex: Int = 0,
    val notePageId: Long? = null,
    val storageRole: MathWidgetStorageRole = MathWidgetStorageRole.LEGACY,
    val embedSourceWorkspacePageIndex: Int? = null,
    val embedSourceWidgetIds: List<Long> = emptyList(),
    val workspaceId: Long? = null,
    val workspacePageId: Long? = null,
    val preciseGeoObjects: List<PreciseMathGeoObjectData> = emptyList(),
    val preciseDependency: MathWidgetDependencySpec? = null,
    val rotationDegrees: Float = 0f,
    /** Source v10: an undefined construction. */
    val undefinedReason: com.lavacrafter.notes.math.MathUndefinedReason? = null,
    /**
     * File v13: [bounds] are relative to the widget's note page instead of document coordinates.
     * Last field (ProtoBuf numbering).
     */
    val boundsOnPage: Boolean = false,
)

/** Version-7 wire shape. Do not reorder or change these Float fields. */
@Serializable
data class LegacyMathWidgetDependencySpec(
    val groupId: Long, val operation: MathEditorOperation, val centerX: Float, val centerY: Float,
    val pointMode: MathPointDefinitionMode = MathPointDefinitionMode.COORDINATE,
    val lineMode: MathLineDefinitionMode = MathLineDefinitionMode.SEGMENT,
    val circleMode: MathCircleDefinitionMode = MathCircleDefinitionMode.RADIUS,
    val pointX: Float? = null, val pointY: Float? = null, val pointConstraintWidgetId: Long? = null, val pointConstraintLineIndex: Int? = null,
    val lineStartX: Float? = null, val lineStartY: Float? = null, val lineEndX: Float? = null, val lineEndY: Float? = null, val lineAngleDegrees: Float? = null, val lineLength: Float? = null,
    val circleCenterX: Float? = null, val circleCenterY: Float? = null, val circleRadius: Float? = null, val circleRadiusPointX: Float? = null, val circleRadiusPointY: Float? = null,
    val circlePoint1X: Float? = null, val circlePoint1Y: Float? = null, val circlePoint2X: Float? = null, val circlePoint2Y: Float? = null, val circlePoint3X: Float? = null, val circlePoint3Y: Float? = null,
    val expression: String = "sin(x)", val variableName: String = "x", val label: String? = null, val frameWidthPx: Float = 640f, val frameHeightPx: Float = 420f,
    val guessX: Float? = null, val guessY: Float? = null, val searchStartValue: Float? = null, val searchEndValue: Float? = null, val searchRadius: Float = 250f,
    val n: Int = 2, val angle: Float = 0f, val useRadians: Boolean = false, val axisStartX: Float? = null, val axisStartY: Float? = null, val axisEndX: Float? = null, val axisEndY: Float? = null,
    val selectedWidgetId: Long? = null, val selectedWidgetIds: List<Long> = emptyList(), val measurementDisplayMode: MathMeasurementDisplayMode = MathMeasurementDisplayMode.HOVER_TAP_ONLY,
    val sourceWidgetIds: List<Long> = emptyList(),
)

@Serializable
data class RectSnapshot(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

@Serializable
data class MatrixSnapshot(
    val values: List<Float>
) {
    companion object {
        fun identity(): MatrixSnapshot {
            return MatrixSnapshot(
                values = listOf(
                    1f, 0f, 0f,
                    0f, 1f, 0f,
                    0f, 0f, 1f
                )
            )
        }
    }
}

@Serializable
sealed class MathGeoObjectData {
    @Serializable
    data class Point(
        val x: Float,
        val y: Float,
        val radius: Float,
        val color: Int,
        val alpha: Float,
        val label: String? = null,
        val constraintLineWidgetId: Long? = null,
        val constraintLineIndex: Int? = null,
        val constraintLineStartX: Float? = null,
        val constraintLineStartY: Float? = null,
        val constraintLineEndX: Float? = null,
        val constraintLineEndY: Float? = null
    ) : MathGeoObjectData()

    @Serializable
    data class LineSegment(
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float,
        val strokeWidth: Float,
        val color: Int,
        val alpha: Float,
        val representation: LineRepresentation = LineRepresentation.SEGMENT,
        val label: String? = null
    ) : MathGeoObjectData()

    @Serializable
    data class Circle(
        val centerX: Float,
        val centerY: Float,
        val radius: Float,
        val strokeWidth: Float,
        val color: Int,
        val alpha: Float,
        val fillColor: Int? = null,
        val fillAlpha: Float = 0f,
        val label: String? = null
    ) : MathGeoObjectData()

    @Serializable
    data class FunctionGraph(
        val expression: String,
        val variableName: String,
        val strokeWidth: Float,
        val color: Int,
        val alpha: Float,
        val sampleSpacingPx: Float,
        val orientation: GraphOrientation = GraphOrientation.Y_OF_X,
        val domainStart: Float? = null,
        val domainEnd: Float? = null,
        val label: String? = null
    ) : MathGeoObjectData()
}

@Serializable
sealed class PreciseMathGeoObjectData {
    @Serializable
    data class Point(
        val x: Double, val y: Double, val radius: Float, val color: Int, val alpha: Float,
        val label: String? = null, val constraintLineWidgetId: Long? = null, val constraintLineIndex: Int? = null,
        val constraintLineStartX: Double? = null, val constraintLineStartY: Double? = null,
        val constraintLineEndX: Double? = null, val constraintLineEndY: Double? = null,
        val metadata: com.lavacrafter.notes.math.MathObjectMetadata? = null,
    ) : PreciseMathGeoObjectData()

    @Serializable
    data class LineSegment(
        val startX: Double, val startY: Double, val endX: Double, val endY: Double,
        val strokeWidth: Float, val color: Int, val alpha: Float,
        val representation: LineRepresentation = LineRepresentation.SEGMENT, val label: String? = null,
        val metadata: com.lavacrafter.notes.math.MathObjectMetadata? = null,
    ) : PreciseMathGeoObjectData()

    @Serializable
    data class Circle(
        val centerX: Double, val centerY: Double, val radius: Double,
        val strokeWidth: Float, val color: Int, val alpha: Float,
        val fillColor: Int? = null, val fillAlpha: Float = 0f, val label: String? = null,
        val metadata: com.lavacrafter.notes.math.MathObjectMetadata? = null,
    ) : PreciseMathGeoObjectData()

    @Serializable
    data class FunctionGraph(
        val expression: String, val variableName: String, val strokeWidth: Float, val color: Int,
        val alpha: Float, val sampleSpacingPx: Float,
        val orientation: GraphOrientation = GraphOrientation.Y_OF_X,
        val domainStart: Double? = null, val domainEnd: Double? = null, val label: String? = null,
        val rawInput: String? = null,
        val metadata: com.lavacrafter.notes.math.MathObjectMetadata? = null,
    ) : PreciseMathGeoObjectData()

    /** Source v10: a parametric, polar or implicit curve; only its raw text and range are mathematical source. */
    @Serializable
    data class Curve(
        val rawInput: String, val kind: com.lavacrafter.notes.math.MathCurveKind,
        val parameterStart: com.lavacrafter.notes.math.MathScalarInput, val parameterEnd: com.lavacrafter.notes.math.MathScalarInput,
        val strokeWidth: Float, val color: Int, val alpha: Float, val label: String? = null,
        val metadata: com.lavacrafter.notes.math.MathObjectMetadata? = null,
    ) : PreciseMathGeoObjectData()
}

/**
 * The oldest source version that holds these widgets: curves and undefined constructions
 * need v10, so older apps refuse rather than misread (draw a stale undefined object).
 */
/** Math snapshot versions this app reads; anything above was written by a newer app. */
internal val READABLE_MATH_SNAPSHOT_VERSIONS: Set<Int> = (7..13).toSet()

/**
 * A math file from a newer app is refused, never set aside: that app reads it fine, so quarantining it
 * here (a downgrade, a restored backup) would delete the note's math to save opening it without it.
 */
internal fun newerMathSnapshot(version: Int, file: java.io.File): Nothing = throw java.io.IOException(
    "Math written by a newer app (version $version, this app reads up to ${READABLE_MATH_SNAPSHOT_VERSIONS.max()}): ${file.path}")

/**
 * The oldest source version that can hold [widgets]: v12 for points carrying an exact solution
 * set, v11 for derivatives and function tangents (older versions would rebuild them as nothing),
 * v10 for curves and undefined objects.
 */
internal fun requiredMathSourceVersion(widgets: List<MathWidgetData>): Int = when {
    widgets.any { widget -> widget.preciseGeoObjects.any { (it as? PreciseMathGeoObjectData.Point)?.metadata?.solution != null } } -> 12
    widgets.any { widget -> widget.preciseDependency?.operation == com.lavacrafter.notes.math.MathEditorOperation.DERIVATIVE ||
        widget.preciseGeoObjects.any { it is PreciseMathGeoObjectData.LineSegment &&
            it.metadata?.derivedValues?.containsKey(com.lavacrafter.notes.math.FUNCTION_TANGENT_SLOPE_KEY) == true } } -> 11
    widgets.any { widget -> widget.undefinedReason != null || widget.preciseGeoObjects.any { it is PreciseMathGeoObjectData.Curve } } -> 10
    else -> 9
}

/**
 * The version a branch embed snapshot or a page's `math.bin` is written with. Content that needs v10 or
 * later (curves, undefined reasons, derivatives, tangents, solution sets) is labelled with that version so
 * an older host refuses the file instead of misreading it; anything else stays v7, which older hosts read.
 * Bounds saved relative to their page need v13: an older host would draw them as document coordinates.
 */
internal fun requiredMathWidgetFileVersion(widgets: List<MathWidgetData>): Int = when {
    widgets.any(MathWidgetData::boundsOnPage) -> 13
    else -> requiredMathSourceVersion(widgets).takeIf { it >= 10 } ?: 7
}

fun MathWidget.toSnapshot(): MathWidgetData {
    val boundsOnPage = boundsOnPageOrNull()
    return MathWidgetData(
        id = id,
        bounds = (boundsOnPage ?: bounds).toSnapshot(),
        contentViewport = contentViewport?.toSnapshot(),
        transform = transform.toSnapshot(),
        rotationDegrees = rotationDegrees,
        // The v7 list has no curves; v10 readers use the precise list.
        geoObjects = geoObjects.mapNotNull { it.toLegacySnapshot() },
        preciseGeoObjects = geoObjects.map { it.toPreciseSnapshot() },
        gridVisible = gridVisible,
        axisVisible = axisVisible,
        gridSpacingPx = gridSpacingPx,
        gridSubdivisions = gridSubdivisions,
        backgroundColor = backgroundColor,
        frameColor = frameColor,
        gridColor = gridColor,
        axisColor = axisColor,
        label = label,
        showMeasurements = measurementDisplayMode != MathMeasurementDisplayMode.OFF,
        measurementDisplayMode = measurementDisplayMode,
        interactionMode = interactionMode,
        dependency = dependency?.toLegacySnapshot(),
        preciseDependency = dependency,
        pageIndex = pageIndex,
        notePageId = notePageId,
        storageRole = storageRole,
        workspaceId = workspaceId,
        workspacePageId = workspacePageId,
        embedSourceWorkspacePageIndex = embedSourceWorkspacePageIndex,
        embedSourceWidgetIds = embedSourceWidgetIds,
        undefinedReason = undefinedReason,
        boundsOnPage = boundsOnPage != null,
    )
}

fun MathWidgetData.toMathWidget(): MathWidget {
    val resolvedMeasurementDisplayMode = if (measurementDisplayMode != MathMeasurementDisplayMode.HOVER_TAP_ONLY || showMeasurements) {
        measurementDisplayMode
    } else {
        MathMeasurementDisplayMode.OFF
    }
    return MathWidget(
        id = id,
        geoObjects = preciseGeoObjects.takeIf { it.isNotEmpty() }
            ?.map { it.toGeoObject() }
            ?: geoObjects.map { it.toGeoObject() },
        bounds = bounds.toRectF(),
        contentViewport = contentViewport?.toRectF(),
        transform = transform.toMatrix(),
        rotationDegrees = rotationDegrees.takeIf(Float::isFinite) ?: 0f,
        gridVisible = gridVisible,
        axisVisible = axisVisible,
        gridSpacingPx = gridSpacingPx,
        gridSubdivisions = gridSubdivisions,
        backgroundColor = backgroundColor,
        frameColor = frameColor,
        gridColor = gridColor,
        axisColor = axisColor,
        label = label,
        measurementDisplayMode = resolvedMeasurementDisplayMode,
        showMeasurements = showMeasurements,
        interactionMode = interactionMode,
        dependency = preciseDependency ?: dependency?.toRuntime(),
        pageIndex = pageIndex.coerceAtLeast(0),
        notePageId = notePageId?.takeIf { it > 0L },
        storageRole = storageRole,
        workspaceId = workspaceId?.takeIf { it > 0L },
        workspacePageId = workspacePageId?.takeIf { it > 0L },
        embedSourceWorkspacePageIndex = embedSourceWorkspacePageIndex?.coerceAtLeast(0),
        embedSourceWidgetIds = embedSourceWidgetIds.filter { it > 0L }.distinct(),
        undefinedReason = undefinedReason,
        pagePlacement = if (boundsOnPage) MathPagePlacement(0f, 0f, bounds.toRectF()) else null,
    )
}

private fun GeoObject.toLegacySnapshot(): MathGeoObjectData? {
    return when (this) {
        is GeoObject.Curve -> null
        is GeoObject.Point -> MathGeoObjectData.Point(
            x = x.toFloat(),
            y = y.toFloat(),
            radius = radius,
            color = color,
            alpha = alpha,
            label = label,
            constraintLineWidgetId = constraintLineWidgetId,
            constraintLineIndex = constraintLineIndex,
            constraintLineStartX = constraintLineStartX?.toFloat(),
            constraintLineStartY = constraintLineStartY?.toFloat(),
            constraintLineEndX = constraintLineEndX?.toFloat(),
            constraintLineEndY = constraintLineEndY?.toFloat()
        )
        is GeoObject.LineSegment -> MathGeoObjectData.LineSegment(
            startX = startX.toFloat(),
            startY = startY.toFloat(),
            endX = endX.toFloat(),
            endY = endY.toFloat(),
            strokeWidth = strokeWidth,
            color = color,
            alpha = alpha,
            representation = representation,
            label = label
        )
        is GeoObject.Circle -> MathGeoObjectData.Circle(
            centerX = centerX.toFloat(),
            centerY = centerY.toFloat(),
            radius = radius.toFloat(),
            strokeWidth = strokeWidth,
            color = color,
            alpha = alpha,
            fillColor = fillColor,
            fillAlpha = fillAlpha,
            label = label
        )
        is GeoObject.FunctionGraph -> MathGeoObjectData.FunctionGraph(
            expression = expression,
            variableName = variableName,
            strokeWidth = strokeWidth,
            color = color,
            alpha = alpha,
            sampleSpacingPx = sampleSpacingPx,
            orientation = orientation,
            domainStart = domainStart?.toFloat(),
            domainEnd = domainEnd?.toFloat(),
            label = label
        )
    }
}

private fun MathGeoObjectData.toGeoObject(): GeoObject {
    return when (this) {
        is MathGeoObjectData.Point -> GeoObject.Point(
            x = x.toDouble(),
            y = y.toDouble(),
            radius = radius,
            color = color,
            alpha = alpha,
            label = label,
            constraintLineWidgetId = constraintLineWidgetId,
            constraintLineIndex = constraintLineIndex,
            constraintLineStartX = constraintLineStartX?.toDouble(),
            constraintLineStartY = constraintLineStartY?.toDouble(),
            constraintLineEndX = constraintLineEndX?.toDouble(),
            constraintLineEndY = constraintLineEndY?.toDouble()
        )
        is MathGeoObjectData.LineSegment -> GeoObject.LineSegment(
            startX = startX.toDouble(),
            startY = startY.toDouble(),
            endX = endX.toDouble(),
            endY = endY.toDouble(),
            strokeWidth = strokeWidth,
            color = color,
            alpha = alpha,
            representation = representation,
            label = label
        )
        is MathGeoObjectData.Circle -> GeoObject.Circle(
            centerX = centerX.toDouble(),
            centerY = centerY.toDouble(),
            radius = radius.toDouble(),
            strokeWidth = strokeWidth,
            color = color,
            alpha = alpha,
            fillColor = fillColor,
            fillAlpha = fillAlpha,
            label = label
        )
        is MathGeoObjectData.FunctionGraph -> GeoObject.FunctionGraph(
            expression = expression,
            variableName = variableName,
            strokeWidth = strokeWidth,
            color = color,
            alpha = alpha,
            sampleSpacingPx = sampleSpacingPx,
            orientation = orientation,
            domainStart = domainStart?.toDouble(),
            domainEnd = domainEnd?.toDouble(),
            label = label
        )
    }
}

internal fun GeoObject.toPreciseSnapshot(): PreciseMathGeoObjectData = when (this) {
    is GeoObject.Point -> PreciseMathGeoObjectData.Point(
        x, y, radius, color, alpha, label, constraintLineWidgetId, constraintLineIndex,
        constraintLineStartX, constraintLineStartY, constraintLineEndX, constraintLineEndY, metadata,
    )
    is GeoObject.LineSegment -> PreciseMathGeoObjectData.LineSegment(
        startX, startY, endX, endY, strokeWidth, color, alpha, representation, label, metadata,
    )
    is GeoObject.Circle -> PreciseMathGeoObjectData.Circle(
        centerX, centerY, radius, strokeWidth, color, alpha, fillColor, fillAlpha, label, metadata,
    )
    is GeoObject.FunctionGraph -> PreciseMathGeoObjectData.FunctionGraph(
        expression, variableName, strokeWidth, color, alpha, sampleSpacingPx,
        orientation, domainStart, domainEnd, label, rawInput, metadata,
    )
    is GeoObject.Curve -> PreciseMathGeoObjectData.Curve(
        rawInput, kind, parameterStart, parameterEnd, strokeWidth, color, alpha, label, metadata,
    )
}

private fun PreciseMathGeoObjectData.toGeoObject(): GeoObject = when (this) {
    is PreciseMathGeoObjectData.Point -> GeoObject.Point(
        x = x, y = y, radius = radius, color = color, alpha = alpha, label = label,
        constraintLineWidgetId = constraintLineWidgetId, constraintLineIndex = constraintLineIndex,
        constraintLineStartX = constraintLineStartX, constraintLineStartY = constraintLineStartY,
        constraintLineEndX = constraintLineEndX, constraintLineEndY = constraintLineEndY,
        metadata = metadata,
    )
    is PreciseMathGeoObjectData.LineSegment -> GeoObject.LineSegment(
        startX = startX, startY = startY, endX = endX, endY = endY,
        strokeWidth = strokeWidth, color = color, alpha = alpha, representation = representation, label = label,
        metadata = metadata,
    )
    is PreciseMathGeoObjectData.Circle -> GeoObject.Circle(
        centerX = centerX, centerY = centerY, radius = radius,
        strokeWidth = strokeWidth, color = color, alpha = alpha, fillColor = fillColor, fillAlpha = fillAlpha, label = label,
        metadata = metadata,
    )
    is PreciseMathGeoObjectData.FunctionGraph -> GeoObject.FunctionGraph(
        expression = expression, variableName = variableName, strokeWidth = strokeWidth, color = color,
        alpha = alpha, sampleSpacingPx = sampleSpacingPx, orientation = orientation,
        domainStart = domainStart, domainEnd = domainEnd, label = label, rawInput = rawInput,
        metadata = metadata,
    )
    is PreciseMathGeoObjectData.Curve -> GeoObject.Curve(
        rawInput = rawInput, kind = kind, parameterStart = parameterStart, parameterEnd = parameterEnd,
        strokeWidth = strokeWidth, color = color, alpha = alpha, label = label, metadata = metadata,
    )
}

private fun MathWidgetDependencySpec.toLegacySnapshot() = LegacyMathWidgetDependencySpec(
    groupId, operation, centerX.toFloat(), centerY.toFloat(), pointMode, lineMode, circleMode,
    pointX?.toFloat(), pointY?.toFloat(), pointConstraintWidgetId, pointConstraintLineIndex,
    lineStartX?.toFloat(), lineStartY?.toFloat(), lineEndX?.toFloat(), lineEndY?.toFloat(),
    lineAngleDegrees?.toFloat(), lineLength?.toFloat(),
    circleCenterX?.toFloat(), circleCenterY?.toFloat(), circleRadius?.toFloat(),
    circleRadiusPointX?.toFloat(), circleRadiusPointY?.toFloat(),
    circlePoint1X?.toFloat(), circlePoint1Y?.toFloat(), circlePoint2X?.toFloat(), circlePoint2Y?.toFloat(),
    circlePoint3X?.toFloat(), circlePoint3Y?.toFloat(), expression, variableName, label,
    frameWidthPx.toFloat(), frameHeightPx.toFloat(), guessX?.toFloat(), guessY?.toFloat(), searchStartValue?.toFloat(),
    searchEndValue?.toFloat(), searchRadius.toFloat(), n, angle.toFloat(), useRadians,
    axisStartX?.toFloat(), axisStartY?.toFloat(), axisEndX?.toFloat(), axisEndY?.toFloat(),
    selectedWidgetId, selectedWidgetIds, measurementDisplayMode, sourceWidgetIds,
)

private fun LegacyMathWidgetDependencySpec.toRuntime() = MathWidgetDependencySpec(
    groupId, operation, centerX.toDouble(), centerY.toDouble(), pointMode, lineMode, circleMode,
    pointX?.toDouble(), pointY?.toDouble(), pointConstraintWidgetId, pointConstraintLineIndex,
    lineStartX?.toDouble(), lineStartY?.toDouble(), lineEndX?.toDouble(), lineEndY?.toDouble(),
    lineAngleDegrees?.toDouble(), lineLength?.toDouble(),
    circleCenterX?.toDouble(), circleCenterY?.toDouble(), circleRadius?.toDouble(),
    circleRadiusPointX?.toDouble(), circleRadiusPointY?.toDouble(),
    circlePoint1X?.toDouble(), circlePoint1Y?.toDouble(), circlePoint2X?.toDouble(), circlePoint2Y?.toDouble(),
    circlePoint3X?.toDouble(), circlePoint3Y?.toDouble(), expression, variableName, label,
    frameWidthPx.toDouble(), frameHeightPx.toDouble(), guessX?.toDouble(), guessY?.toDouble(), searchStartValue?.toDouble(),
    searchEndValue?.toDouble(), searchRadius.toDouble(), n, angle.toDouble(), useRadians,
    axisStartX?.toDouble(), axisStartY?.toDouble(), axisEndX?.toDouble(), axisEndY?.toDouble(),
    selectedWidgetId, selectedWidgetIds, measurementDisplayMode, sourceWidgetIds,
)

private fun RectF.toSnapshot(): RectSnapshot {
    return RectSnapshot(left = left, top = top, right = right, bottom = bottom)
}

private fun RectSnapshot.toRectF(): RectF {
    return RectF(left, top, right, bottom)
}

private fun Matrix.toSnapshot(): MatrixSnapshot {
    val values = FloatArray(9)
    getValues(values)
    return MatrixSnapshot(values = values.toList())
}

private fun MatrixSnapshot.toMatrix(): Matrix {
    val matrix = Matrix()
    if (values.size == 9) {
        matrix.setValues(values.toFloatArray())
    }
    return matrix
}
