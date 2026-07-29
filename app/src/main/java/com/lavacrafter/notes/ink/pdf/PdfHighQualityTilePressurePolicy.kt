package com.lavacrafter.notes.ink.pdf

/**
 * Tracks a temporary HIGH tile edge ceiling after allocation or protected-budget pressure.
 * Recovery requires both a quiet period and several successful visible HIGH admissions so a
 * single transient success cannot immediately recreate the allocation pattern that just failed.
 */
internal data class PdfHighQualityTilePressureState(
    val requiredScaleBits: Int,
    val ceilingPx: Int,
    val lastPressureUptimeMs: Long,
    val successfulVisibleAdmissions: Int,
)

internal object PdfHighQualityTilePressurePolicy {
    const val RECOVERY_COOLDOWN_MS: Long = 2_000L
    const val REQUIRED_SUCCESSFUL_VISIBLE_ADMISSIONS: Int = 4

    fun recordPressure(
        previous: PdfHighQualityTilePressureState?,
        requiredScale: Float,
        childCeilingPx: Int,
        nowUptimeMs: Long,
    ): PdfHighQualityTilePressureState {
        val requiredScaleBits = requiredScale.toBits()
        return if (previous?.requiredScaleBits == requiredScaleBits) {
            previous.copy(
                ceilingPx = minOf(previous.ceilingPx, childCeilingPx),
                lastPressureUptimeMs = nowUptimeMs,
                successfulVisibleAdmissions = 0,
            )
        } else {
            PdfHighQualityTilePressureState(
                requiredScaleBits = requiredScaleBits,
                ceilingPx = childCeilingPx,
                lastPressureUptimeMs = nowUptimeMs,
                successfulVisibleAdmissions = 0,
            )
        }
    }

    fun recordVisibleAdmission(
        previous: PdfHighQualityTilePressureState?,
        requiredScale: Float,
    ): PdfHighQualityTilePressureState? {
        if (previous?.requiredScaleBits != requiredScale.toBits()) return null
        return previous.copy(
            successfulVisibleAdmissions =
                (previous.successfulVisibleAdmissions + 1).coerceAtMost(REQUIRED_SUCCESSFUL_VISIBLE_ADMISSIONS),
        )
    }

    fun shouldRecover(
        state: PdfHighQualityTilePressureState,
        requiredScale: Float,
        nowUptimeMs: Long,
    ): Boolean {
        if (state.requiredScaleBits != requiredScale.toBits()) return false
        val quietDurationMs = (nowUptimeMs - state.lastPressureUptimeMs).coerceAtLeast(0L)
        return quietDurationMs >= RECOVERY_COOLDOWN_MS &&
            state.successfulVisibleAdmissions >= REQUIRED_SUCCESSFUL_VISIBLE_ADMISSIONS
    }
}
