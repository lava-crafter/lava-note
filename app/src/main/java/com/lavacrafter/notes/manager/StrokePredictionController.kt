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
    private var predictor: MotionEventPredictor? = if (enabled) {
        runCatching { predictorFactory.create(inputView) }.getOrNull()
    } else null

    fun record(event: MotionEvent) {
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
}
