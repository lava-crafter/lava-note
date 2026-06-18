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
import android.view.InputDevice
import androidx.input.motionprediction.common.Configuration
import androidx.input.motionprediction.kalman.MultiPointerPredictor
import java.util.Locale

data class StrokePredictionProfile(
    val reportIntervalMs: Int,
    val predictionHorizonMs: Int,
    val handoffDebounceMs: Long,
    val enabled: Boolean
)

fun resolveStrokePredictionProfile(
    refreshRateHz: Float,
    isStylusInput: Boolean,
    isSamsungSpenLike: Boolean
): StrokePredictionProfile {
    if (!isStylusInput) {
        return StrokePredictionProfile(
            reportIntervalMs = 0,
            predictionHorizonMs = 0,
            handoffDebounceMs = 0L,
            enabled = false
        )
    }

    val bucket = when {
        refreshRateHz >= 132f -> 144
        refreshRateHz >= 108f -> 120
        refreshRateHz >= 80f -> 90
        else -> 60
    }

    val reportIntervalMs = when (bucket) {
        60 -> 17
        90 -> 11
        120 -> 8
        else -> 7
    }

    val basePredictionMs = when (bucket) {
        60 -> 18
        90 -> 12
        120 -> 9
        else -> 8
    }

    val predictionHorizonMs = if (isSamsungSpenLike) {
        val samsungHorizonReductionMs = when (bucket) {
            60 -> 2
            90 -> 3
            120 -> 5
            else -> 5
        }
        (basePredictionMs - samsungHorizonReductionMs).coerceAtLeast(4)
    } else {
        basePredictionMs
    }

    val handoffDebounceMs = when (bucket) {
        60 -> 5L // Reduced for more aggressive response (was 10L)
        90 -> 4L  // Reduced for more aggressive response (was 8L)
        120 -> 3L // Reduced for more aggressive response (was 6L)
        else -> 2L // Reduced for more aggressive response (was 4L)
    }

    return StrokePredictionProfile(
        reportIntervalMs = reportIntervalMs,
        predictionHorizonMs = predictionHorizonMs,
        handoffDebounceMs = handoffDebounceMs,
        enabled = true
    )
}

fun isSamsungSpenLike(event: MotionEvent): Boolean {
    val deviceName = event.device?.name?.lowercase(Locale.ROOT).orEmpty()
    if (deviceName.contains("s pen") || deviceName.contains("spen") || deviceName.contains("samsung")) {
        return true
    }

    val toolType = event.getToolType(event.actionIndex)
    return toolType == MotionEvent.TOOL_TYPE_STYLUS || event.isFromSource(InputDevice.SOURCE_STYLUS)
}

class StrokePredictionSession(profile: StrokePredictionProfile) {
    private val predictor = if (profile.enabled) {
        MultiPointerPredictor(Configuration.STRATEGY_BALANCED).apply {
            setReportRate(profile.reportIntervalMs)
        }
    } else {
        null
    }

    private val predictionHorizonMs = profile.predictionHorizonMs

    fun record(event: MotionEvent): MotionEvent? {
        val activePredictor = predictor ?: return null
        activePredictor.onTouchEvent(event)
        return activePredictor.predict(predictionHorizonMs)
    }
}