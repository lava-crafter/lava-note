package com.lavacrafter.notes.manager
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


import android.view.MotionEvent
import android.view.View
import androidx.input.motionprediction.MotionEventPredictor
import java.util.Locale
import kotlin.math.hypot

internal fun interface MotionEventPredictorFactory {
    fun create(inputView: View): MotionEventPredictor?
}

internal val defaultMotionEventPredictorFactory = MotionEventPredictorFactory { inputView ->
    MotionEventPredictor.newInstance(inputView)
}

data class StrokePredictionProfile(
    val enabled: Boolean
)

fun resolveStrokePredictionProfile(
    isStylusInput: Boolean,
): StrokePredictionProfile {
    if (!isStylusInput) {
        return StrokePredictionProfile(
            enabled = false
        )
    }

    return StrokePredictionProfile(
        enabled = true
    )
}

fun isSamsungSpenLike(event: MotionEvent): Boolean {
    return isSamsungSpenDeviceName(event.device?.name)
}

internal fun isSamsungSpenDeviceName(deviceName: String?): Boolean {
    val normalizedName = deviceName?.lowercase(Locale.ROOT).orEmpty()
    return normalizedName.contains("s pen") ||
        normalizedName.contains("spen") ||
        normalizedName.contains("sec_e-pen") ||
        normalizedName.contains("sec e-pen")
}

internal class StrokePredictionSession(
    inputView: View,
    enabled: Boolean,
    predictorFactory: MotionEventPredictorFactory = defaultMotionEventPredictorFactory,
) {
    private val qualityGate = StrokePredictionQualityGate()
    private var predictor: MotionEventPredictor? = if (enabled) {
        runCatching { predictorFactory.create(inputView) }.getOrNull()
    } else null

    val isAvailable: Boolean
        get() = predictor != null

    fun start(event: MotionEvent, pointerId: Int) {
        qualityGate.start(event, pointerId)
        recordWithPredictor(event)
    }

    fun record(event: MotionEvent) {
        qualityGate.record(event)
        recordWithPredictor(event)
    }

    private fun recordWithPredictor(event: MotionEvent) {
        val activePredictor = predictor ?: return
        if (runCatching { activePredictor.record(event) }.isFailure) {
            predictor = null
        }
    }

    fun predict(): MotionEvent? {
        val activePredictor = predictor ?: return null
        return runCatching { activePredictor.predict() }
            .onFailure { predictor = null }
            .getOrNull()
    }

    /**
     * Rejects predictions that would turn a short-lived extrapolation error into visible ink.
     * The real [MotionEvent] is still sent to Ink when this returns false.
     */
    fun isPredictionUsable(prediction: MotionEvent, pointerId: Int): Boolean {
        return qualityGate.isPredictionUsable(prediction, pointerId)
    }
}

/**
 * A small screen-space guard around the platform/Jetpack predictor. It intentionally does not
 * create replacement points: Ink remains the only stroke model and predictions stay disposable.
 */
internal class StrokePredictionQualityGate {
    private var trackedPointerId = MotionEvent.INVALID_POINTER_ID
    private var olderX = 0f
    private var olderY = 0f
    private var olderTimeMs = Long.MIN_VALUE
    private var previousX = 0f
    private var previousY = 0f
    private var previousTimeMs = Long.MIN_VALUE
    private var latestX = 0f
    private var latestY = 0f
    private var latestTimeMs = Long.MIN_VALUE
    private var distinctSampleCount = 0

    fun start(event: MotionEvent, pointerId: Int) {
        reset(pointerId)
        record(event)
    }

    fun record(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            reset(event.getPointerId(event.actionIndex))
        } else if (trackedPointerId == MotionEvent.INVALID_POINTER_ID && event.pointerCount > 0) {
            trackedPointerId = event.getPointerId(event.actionIndex.coerceIn(0, event.pointerCount - 1))
        }
        val pointerIndex = event.findPointerIndex(trackedPointerId)
        if (pointerIndex == -1) return

        for (historyIndex in 0 until event.historySize) {
            recordSample(
                x = event.getHistoricalX(pointerIndex, historyIndex),
                y = event.getHistoricalY(pointerIndex, historyIndex),
                timeMs = event.getHistoricalEventTime(historyIndex),
            )
        }
        recordSample(event.getX(pointerIndex), event.getY(pointerIndex), event.eventTime)
    }

    fun isPredictionUsable(prediction: MotionEvent, pointerId: Int): Boolean {
        if (pointerId != trackedPointerId || distinctSampleCount < MIN_DISTINCT_REAL_SAMPLES) return false
        val pointerIndex = prediction.findPointerIndex(pointerId)
        if (pointerIndex == -1 || latestTimeMs == Long.MIN_VALUE || previousTimeMs == Long.MIN_VALUE) return false

        val incomingX = latestX - previousX
        val incomingY = latestY - previousY
        val incomingDistance = hypot(incomingX, incomingY)
        val incomingDurationMs = latestTimeMs - previousTimeMs
        if (incomingDistance < MIN_DIRECTION_DISTANCE_PX || incomingDurationMs <= 0L) return false

        if (olderTimeMs != Long.MIN_VALUE) {
            val priorX = previousX - olderX
            val priorY = previousY - olderY
            val priorDistance = hypot(priorX, priorY)
            if (priorDistance >= MIN_DIRECTION_DISTANCE_PX &&
                directionCosine(priorX, priorY, priorDistance, incomingX, incomingY, incomingDistance) <
                    MIN_REAL_TURN_COSINE
            ) {
                return false
            }
        }

        for (historyIndex in 0 until prediction.historySize) {
            if (!isPredictionSampleUsable(
                    predictedX = prediction.getHistoricalX(pointerIndex, historyIndex),
                    predictedY = prediction.getHistoricalY(pointerIndex, historyIndex),
                    predictedTimeMs = prediction.getHistoricalEventTime(historyIndex),
                    incomingX = incomingX,
                    incomingY = incomingY,
                    incomingDistance = incomingDistance,
                    incomingDurationMs = incomingDurationMs,
                )
            ) {
                return false
            }
        }
        return isPredictionSampleUsable(
            predictedX = prediction.getX(pointerIndex),
            predictedY = prediction.getY(pointerIndex),
            predictedTimeMs = prediction.eventTime,
            incomingX = incomingX,
            incomingY = incomingY,
            incomingDistance = incomingDistance,
            incomingDurationMs = incomingDurationMs,
        )
    }

    private fun isPredictionSampleUsable(
        predictedX: Float,
        predictedY: Float,
        predictedTimeMs: Long,
        incomingX: Float,
        incomingY: Float,
        incomingDistance: Float,
        incomingDurationMs: Long,
    ): Boolean {
        if (!predictedX.isFinite() || !predictedY.isFinite()) return false
        val horizonMs = predictedTimeMs - latestTimeMs
        if (horizonMs !in 1L..MAX_PREDICTION_HORIZON_MS) return false

        val predictedDeltaX = predictedX - latestX
        val predictedDeltaY = predictedY - latestY
        val predictedDistance = hypot(predictedDeltaX, predictedDeltaY)
        if (predictedDistance < MIN_PREDICTION_DISTANCE_PX) return false
        if (directionCosine(
                incomingX,
                incomingY,
                incomingDistance,
                predictedDeltaX,
                predictedDeltaY,
                predictedDistance,
            ) < MIN_PREDICTION_DIRECTION_COSINE
        ) {
            return false
        }

        val expectedDistance = incomingDistance * horizonMs.toFloat() / incomingDurationMs.toFloat()
        val maximumDistance = expectedDistance * MAX_DISTANCE_MULTIPLIER + DISTANCE_TOLERANCE_PX
        return predictedDistance <= maximumDistance
    }

    private fun reset(pointerId: Int) {
        trackedPointerId = pointerId
        olderTimeMs = Long.MIN_VALUE
        previousTimeMs = Long.MIN_VALUE
        latestTimeMs = Long.MIN_VALUE
        distinctSampleCount = 0
    }

    private fun recordSample(x: Float, y: Float, timeMs: Long) {
        if (!x.isFinite() || !y.isFinite() || timeMs < latestTimeMs) return
        if (latestTimeMs != Long.MIN_VALUE &&
            hypot(x - latestX, y - latestY) < MIN_DISTINCT_SAMPLE_DISTANCE_PX
        ) {
            if (timeMs > latestTimeMs) latestTimeMs = timeMs
            return
        }

        olderX = previousX
        olderY = previousY
        olderTimeMs = previousTimeMs
        previousX = latestX
        previousY = latestY
        previousTimeMs = latestTimeMs
        latestX = x
        latestY = y
        latestTimeMs = timeMs
        distinctSampleCount += 1
    }

    private fun directionCosine(
        firstX: Float,
        firstY: Float,
        firstLength: Float,
        secondX: Float,
        secondY: Float,
        secondLength: Float,
    ): Float = (firstX * secondX + firstY * secondY) / (firstLength * secondLength)

    private companion object {
        const val MIN_DISTINCT_REAL_SAMPLES = 3
        const val MAX_PREDICTION_HORIZON_MS = 32L
        const val MIN_DISTINCT_SAMPLE_DISTANCE_PX = 0.25f
        const val MIN_DIRECTION_DISTANCE_PX = 0.5f
        const val MIN_PREDICTION_DISTANCE_PX = 0.25f
        const val MIN_REAL_TURN_COSINE = 0.5f
        const val MIN_PREDICTION_DIRECTION_COSINE = 0.5f
        const val MAX_DISTANCE_MULTIPLIER = 1.75f
        const val DISTANCE_TOLERANCE_PX = 1.5f
    }
}
