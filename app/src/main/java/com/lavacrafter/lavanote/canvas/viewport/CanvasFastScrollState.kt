package com.lavacrafter.notes.canvas.viewport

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

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

@Stable
internal class CanvasFastScrollState(
    visibleState: androidx.compose.runtime.MutableState<Boolean>,
    draggingState: androidx.compose.runtime.MutableState<Boolean>,
    visibleUntilMsState: androidx.compose.runtime.MutableLongState,
    lastScrollSampleTimeMsState: androidx.compose.runtime.MutableLongState,
    lastScrollSampleOffsetYState: androidx.compose.runtime.MutableState<Float>,
) {
    var visible by visibleState
    var dragging by draggingState
    private var visibleUntilMs by visibleUntilMsState
    private var lastScrollSampleTimeMs by lastScrollSampleTimeMsState
    private var lastScrollSampleOffsetY by lastScrollSampleOffsetYState

    fun updateVisibility(offsetY: Float, isTransforming: Boolean, flingActive: Boolean, nowMs: Long = SystemClock.uptimeMillis()) {
        val dt = (nowMs - lastScrollSampleTimeMs).coerceAtLeast(1L)
        val dy = kotlin.math.abs(offsetY - lastScrollSampleOffsetY)
        val velocityPxPerSec = dy * 1000f / dt
        if (velocityPxPerSec >= 1400f || flingActive) {
            visible = true
            visibleUntilMs = nowMs + 700L
        } else if (nowMs > visibleUntilMs && !isTransforming) {
            visible = false
        }
        lastScrollSampleTimeMs = nowMs
        lastScrollSampleOffsetY = offsetY
    }
}

@Composable
internal fun rememberCanvasFastScrollState(): CanvasFastScrollState {
    val visibleState = remember { mutableStateOf(false) }
    val draggingState = remember { mutableStateOf(false) }
    val visibleUntilMsState = remember { mutableLongStateOf(0L) }
    val lastScrollSampleTimeMsState = remember { mutableLongStateOf(0L) }
    val lastScrollSampleOffsetYState = remember { mutableStateOf(0f) }
    return remember {
        CanvasFastScrollState(
            visibleState = visibleState,
            draggingState = draggingState,
            visibleUntilMsState = visibleUntilMsState,
            lastScrollSampleTimeMsState = lastScrollSampleTimeMsState,
            lastScrollSampleOffsetYState = lastScrollSampleOffsetYState,
        )
    }
}
