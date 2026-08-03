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

class StrokePredictionSession(inputView: View, enabled: Boolean) {
    private val predictor = if (enabled) {
        runCatching { MotionEventPredictor.newInstance(inputView) }.getOrNull()
    } else {
        null
    }

    fun record(event: MotionEvent) {
        runCatching { predictor?.record(event) }
    }

    fun predict(): MotionEvent? {
        return runCatching { predictor?.predict() }.getOrNull()
    }
}
