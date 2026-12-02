// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

internal fun nativeNumericProjections(texts: Map<String, String>, projections: Map<String, Double>): Map<String, Double> =
    texts.mapNotNull { (key, raw) -> projections[key]?.takeIf { raw == editableMathDouble(it) }?.let { raw to it } }.toMap()

internal fun MathEditorDraft.numericTexts(): Map<String, String> = linkedMapOf(
    "pointX" to pointX,
    "pointY" to pointY,
    "lineStartX" to lineStartX,
    "lineStartY" to lineStartY,
    "lineEndX" to lineEndX,
    "lineEndY" to lineEndY,
    "lineAngleDegrees" to lineAngleDegrees,
    "lineLengthInput" to lineLengthInput,
    "circleCenterX" to circleCenterX,
    "circleCenterY" to circleCenterY,
    "circleRadius" to circleRadius,
    "circleRadiusPointX" to circleRadiusPointX,
    "circleRadiusPointY" to circleRadiusPointY,
    "circlePoint1X" to circlePoint1X,
    "circlePoint1Y" to circlePoint1Y,
    "circlePoint2X" to circlePoint2X,
    "circlePoint2Y" to circlePoint2Y,
    "circlePoint3X" to circlePoint3X,
    "circlePoint3Y" to circlePoint3Y,
    "guessX" to guessX,
    "guessY" to guessY,
    "searchStartValue" to searchStartValue,
    "searchEndValue" to searchEndValue,
    "searchRadius" to searchRadius,
    "frameWidth" to frameWidth,
    "frameHeight" to frameHeight,
    "nDivision" to nDivision,
    "angleValue" to angleValue,
    "axisStartX" to axisStartX,
    "axisStartY" to axisStartY,
    "axisEndX" to axisEndX,
    "axisEndY" to axisEndY,
)

internal fun MathEditorRequest.scalarProjections(): Map<String, Double> = mapOf(
    "pointX" to point?.x,
    "pointY" to point?.y,
    "lineStartX" to lineStart?.x,
    "lineStartY" to lineStart?.y,
    "lineEndX" to lineEnd?.x,
    "lineEndY" to lineEnd?.y,
    "lineAngleDegrees" to lineAngleDegrees,
    "lineLengthInput" to lineLength,
    "circleCenterX" to circleCenter?.x,
    "circleCenterY" to circleCenter?.y,
    "circleRadius" to circleRadius,
    "circleRadiusPointX" to circleRadiusPoint?.x,
    "circleRadiusPointY" to circleRadiusPoint?.y,
    "circlePoint1X" to circlePoint1?.x,
    "circlePoint1Y" to circlePoint1?.y,
    "circlePoint2X" to circlePoint2?.x,
    "circlePoint2Y" to circlePoint2?.y,
    "circlePoint3X" to circlePoint3?.x,
    "circlePoint3Y" to circlePoint3?.y,
    "guessX" to guess?.x,
    "guessY" to guess?.y,
    "searchStartValue" to searchStartValue,
    "searchEndValue" to searchEndValue,
    "searchRadius" to searchRadius,
    "frameWidth" to frameWidthPx,
    "frameHeight" to frameHeightPx,
    "nDivision" to n.toDouble(),
    "angleValue" to angle,
    "axisStartX" to axisStart?.x,
    "axisStartY" to axisStart?.y,
    "axisEndX" to axisEnd?.x,
    "axisEndY" to axisEnd?.y,
).filterValues { it != null }.mapValues { it.value!! }

internal const val CURVE_START_FIELD = "curveStart"
internal const val CURVE_END_FIELD = "curveEnd"

internal fun numericFieldNames(operation: MathEditorOperation, pointMode: MathPointDefinitionMode,
    lineMode: MathLineDefinitionMode, circleMode: MathCircleDefinitionMode, curveRange: Boolean = false): Set<String> {
    val search = setOf("guessX", "guessY", "searchStartValue", "searchEndValue", "searchRadius")
    return when (operation) {
        MathEditorOperation.NEW_PAGE -> setOf("frameWidth", "frameHeight")
        // P7-B4: a parametric or polar curve's parameter range.
        MathEditorOperation.FUNCTION -> if (curveRange) setOf(CURVE_START_FIELD, CURVE_END_FIELD) else emptySet()
        MathEditorOperation.POINT -> setOf("pointX", "pointY") + if (pointMode == MathPointDefinitionMode.INTERSECTION) search else emptySet()
        MathEditorOperation.LINE -> setOf("lineStartX", "lineStartY", "lineEndX", "lineEndY") +
            if (lineMode == MathLineDefinitionMode.ANGLE) setOf("lineAngleDegrees", "lineLengthInput") else emptySet()
        MathEditorOperation.CIRCLE -> if (circleMode == MathCircleDefinitionMode.RADIUS)
            setOf("circleCenterX", "circleCenterY", "circleRadius", "circleRadiusPointX", "circleRadiusPointY")
            else setOf("circlePoint1X", "circlePoint1Y", "circlePoint2X", "circlePoint2Y", "circlePoint3X", "circlePoint3Y")
        MathEditorOperation.N_DIVISION -> setOf("nDivision")
        MathEditorOperation.ROTATE -> search + "angleValue"
        MathEditorOperation.MIRROR_AXIS -> search + setOf("axisStartX", "axisStartY", "axisEndX", "axisEndY")
        else -> search
    }
}
