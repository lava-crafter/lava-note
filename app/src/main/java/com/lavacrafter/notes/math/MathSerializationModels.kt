// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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

@Serializable
data class MathWidgetDependencySpec(
    val groupId: Long, val operation: MathEditorOperation, val centerX: Double, val centerY: Double,
    val pointMode: MathPointDefinitionMode = MathPointDefinitionMode.COORDINATE,
    val lineMode: MathLineDefinitionMode = MathLineDefinitionMode.SEGMENT,
    val circleMode: MathCircleDefinitionMode = MathCircleDefinitionMode.RADIUS,
    val pointX: Double? = null, val pointY: Double? = null, val pointConstraintWidgetId: Long? = null, val pointConstraintLineIndex: Int? = null,
    val lineStartX: Double? = null, val lineStartY: Double? = null, val lineEndX: Double? = null, val lineEndY: Double? = null, val lineAngleDegrees: Double? = null, val lineLength: Double? = null,
    val circleCenterX: Double? = null, val circleCenterY: Double? = null, val circleRadius: Double? = null, val circleRadiusPointX: Double? = null, val circleRadiusPointY: Double? = null,
    val circlePoint1X: Double? = null, val circlePoint1Y: Double? = null, val circlePoint2X: Double? = null, val circlePoint2Y: Double? = null, val circlePoint3X: Double? = null, val circlePoint3Y: Double? = null,
    val expression: String = "sin(x)", val variableName: String = "x", val label: String? = null, val frameWidthPx: Double = 640.0, val frameHeightPx: Double = 420.0,
    val guessX: Double? = null, val guessY: Double? = null, val searchStartValue: Double? = null, val searchEndValue: Double? = null, val searchRadius: Double = 250.0,
    val n: Int = 2, val angle: Double = 0.0, val useRadians: Boolean = false, val axisStartX: Double? = null, val axisStartY: Double? = null, val axisEndX: Double? = null, val axisEndY: Double? = null,
    val selectedWidgetId: Long? = null, val selectedWidgetIds: List<Long> = emptyList(), val measurementDisplayMode: MathMeasurementDisplayMode = MathMeasurementDisplayMode.HOVER_TAP_ONLY,
    val sourceWidgetIds: List<Long> = emptyList(),
    val colorArgb: Int = android.graphics.Color.BLACK,
    val scalarInputs: Map<String, MathScalarInput> = emptyMap(),
)
