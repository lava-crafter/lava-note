package com.lavacrafter.notes.ink

import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

data class HistoryViewportMotion(
    val velocityX: Float,
    val velocityY: Float,
    val sampleAgeMs: Long,
) {
    val isReliable: Boolean
        get() = velocityX.isFinite() && velocityY.isFinite() &&
            sampleAgeMs in 0..MAX_RELIABLE_SAMPLE_AGE_MS &&
            hypot(velocityX.toDouble(), velocityY.toDouble()) >= MIN_RELIABLE_SPEED

    val directionBucket: Int
        get() {
            if (!isReliable) return 0
            val radians = atan2(velocityY.toDouble(), velocityX.toDouble())
            return ((radians / (Math.PI / 4.0)).roundToInt() + 8) % 8 + 1
        }

    companion object {
        val Unreliable = HistoryViewportMotion(0f, 0f, Long.MAX_VALUE)
        private const val MAX_RELIABLE_SAMPLE_AGE_MS = 250L
        private const val MIN_RELIABLE_SPEED = 1.0
    }
}

enum class HistoryPrefetchInteractionHint {
    PostPanOrFling,
    PostZoom,
    Idle,
}

enum class HistoryPrefetchThermalLevel {
    Normal,
    Moderate,
    Severe,
}

data class HistoryPrefetchEnvironment(
    val runtimeActive: Boolean = true,
    val powerSaveMode: Boolean = false,
    val thermalLevel: HistoryPrefetchThermalLevel = HistoryPrefetchThermalLevel.Normal,
) {
    val allowsSpeculativeWork: Boolean
        get() = runtimeActive && !powerSaveMode && thermalLevel == HistoryPrefetchThermalLevel.Normal
}
