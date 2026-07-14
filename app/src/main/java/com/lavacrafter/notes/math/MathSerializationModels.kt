package com.lavacrafter.notes.math

import kotlinx.serialization.Serializable

@Serializable
enum class MathWidgetInteractionMode { DIRECT, LOCKED, FUNCTION, EMBED }

@Serializable
enum class MathWidgetStorageRole { LEGACY, WORKSPACE, NOTE_PAGE, EMBED }

@Serializable
enum class MathMeasurementDisplayMode { ALWAYS_ON, HOVER_TAP_ONLY, OFF }

@Serializable
enum class MathPointDefinitionMode { COORDINATE, INTEGER, INTERSECTION, EXTREMUM_MIN, EXTREMUM_MAX }

@Serializable
enum class MathLineDefinitionMode { SEGMENT, RAY, LINE, ANGLE }

@Serializable
enum class MathCircleDefinitionMode { RADIUS, THREE_POINT }

/** Persisted dependency schema. Field names and defaults intentionally remain unchanged. */
@Serializable
data class MathWidgetDependencySpec(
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
