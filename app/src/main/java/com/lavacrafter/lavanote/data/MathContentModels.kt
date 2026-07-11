package com.lavacrafter.notes.data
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
import com.lavacrafter.notes.math.GraphOrientation
import com.lavacrafter.notes.math.LineRepresentation
import com.lavacrafter.notes.math.MathMeasurementDisplayMode
import com.lavacrafter.notes.math.MathWidgetDependencySpec
import com.lavacrafter.notes.math.MathWidgetInteractionMode
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.MathWidget
import kotlinx.serialization.Serializable

@Serializable
data class MathSnapshot(
    val version: Int = 7,
    // Keep this field position stable so the snapshot remains decodable by the existing serializer.
    val widgets: List<MathWidgetData> = emptyList(),
    val workspaces: List<MathWorkspaceData> = emptyList(),
    val workspacePages: List<MathWorkspacePageData> = emptyList(),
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
    val dependency: MathWidgetDependencySpec? = null,
    val pageIndex: Int = 0,
    val notePageId: Long? = null,
    val storageRole: MathWidgetStorageRole = MathWidgetStorageRole.LEGACY,
    val embedSourceWorkspacePageIndex: Int? = null,
    val embedSourceWidgetIds: List<Long> = emptyList(),
    val workspaceId: Long? = null,
    val workspacePageId: Long? = null,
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

fun MathWidget.toSnapshot(): MathWidgetData {
    return MathWidgetData(
        id = id,
        bounds = bounds.toSnapshot(),
        contentViewport = contentViewport?.toSnapshot(),
        transform = transform.toSnapshot(),
        geoObjects = geoObjects.map { it.toSnapshot() },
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
        dependency = dependency,
        pageIndex = pageIndex,
        notePageId = notePageId,
        storageRole = storageRole,
        workspaceId = workspaceId,
        workspacePageId = workspacePageId,
        embedSourceWorkspacePageIndex = embedSourceWorkspacePageIndex,
        embedSourceWidgetIds = embedSourceWidgetIds,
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
        geoObjects = geoObjects.map { it.toGeoObject() },
        bounds = bounds.toRectF(),
        contentViewport = contentViewport?.toRectF(),
        transform = transform.toMatrix(),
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
        dependency = dependency,
        pageIndex = pageIndex.coerceAtLeast(0),
        notePageId = notePageId?.takeIf { it > 0L },
        storageRole = storageRole,
        workspaceId = workspaceId?.takeIf { it > 0L },
        workspacePageId = workspacePageId?.takeIf { it > 0L },
        embedSourceWorkspacePageIndex = embedSourceWorkspacePageIndex?.coerceAtLeast(0),
        embedSourceWidgetIds = embedSourceWidgetIds.filter { it > 0L }.distinct(),
    )
}

private fun GeoObject.toSnapshot(): MathGeoObjectData {
    return when (this) {
        is GeoObject.Point -> MathGeoObjectData.Point(
            x = x,
            y = y,
            radius = radius,
            color = color,
            alpha = alpha,
            label = label,
            constraintLineWidgetId = constraintLineWidgetId,
            constraintLineIndex = constraintLineIndex,
            constraintLineStartX = constraintLineStartX,
            constraintLineStartY = constraintLineStartY,
            constraintLineEndX = constraintLineEndX,
            constraintLineEndY = constraintLineEndY
        )
        is GeoObject.LineSegment -> MathGeoObjectData.LineSegment(
            startX = startX,
            startY = startY,
            endX = endX,
            endY = endY,
            strokeWidth = strokeWidth,
            color = color,
            alpha = alpha,
            representation = representation,
            label = label
        )
        is GeoObject.Circle -> MathGeoObjectData.Circle(
            centerX = centerX,
            centerY = centerY,
            radius = radius,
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
            domainStart = domainStart,
            domainEnd = domainEnd,
            label = label
        )
    }
}

private fun MathGeoObjectData.toGeoObject(): GeoObject {
    return when (this) {
        is MathGeoObjectData.Point -> GeoObject.Point(
            x = x,
            y = y,
            radius = radius,
            color = color,
            alpha = alpha,
            label = label,
            constraintLineWidgetId = constraintLineWidgetId,
            constraintLineIndex = constraintLineIndex,
            constraintLineStartX = constraintLineStartX,
            constraintLineStartY = constraintLineStartY,
            constraintLineEndX = constraintLineEndX,
            constraintLineEndY = constraintLineEndY
        )
        is MathGeoObjectData.LineSegment -> GeoObject.LineSegment(
            startX = startX,
            startY = startY,
            endX = endX,
            endY = endY,
            strokeWidth = strokeWidth,
            color = color,
            alpha = alpha,
            representation = representation,
            label = label
        )
        is MathGeoObjectData.Circle -> GeoObject.Circle(
            centerX = centerX,
            centerY = centerY,
            radius = radius,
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
            domainStart = domainStart,
            domainEnd = domainEnd,
            label = label
        )
    }
}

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
