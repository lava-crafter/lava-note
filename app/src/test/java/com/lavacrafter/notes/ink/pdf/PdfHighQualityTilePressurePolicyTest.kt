package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfHighQualityTilePressurePolicyTest {
    @Test
    fun repeatedPressureKeepsSmallestCeilingAndResetsSuccessCount() {
        val first = PdfHighQualityTilePressurePolicy.recordPressure(
            previous = null,
            requiredScale = 4f,
            childCeilingPx = 512,
            nowUptimeMs = 100L,
        ).copy(successfulVisibleAdmissions = 3)

        val repeated = PdfHighQualityTilePressurePolicy.recordPressure(
            previous = first,
            requiredScale = 4f,
            childCeilingPx = 256,
            nowUptimeMs = 300L,
        )

        assertEquals(4f.toBits(), repeated.requiredScaleBits)
        assertEquals(256, repeated.ceilingPx)
        assertEquals(300L, repeated.lastPressureUptimeMs)
        assertEquals(0, repeated.successfulVisibleAdmissions)
    }

    @Test
    fun largerRetryAtSameScaleCannotRaiseExistingCeiling() {
        val previous = pressure(ceilingPx = 256)

        val repeated = PdfHighQualityTilePressurePolicy.recordPressure(
            previous = previous,
            requiredScale = 4f,
            childCeilingPx = 512,
            nowUptimeMs = 300L,
        )

        assertEquals(256, repeated.ceilingPx)
    }

    @Test
    fun successfulAdmissionsBeforeCooldownDoNotRecover() {
        val readyByCount = recordAdmissions(
            pressure(lastPressureUptimeMs = 1_000L),
            PdfHighQualityTilePressurePolicy.REQUIRED_SUCCESSFUL_VISIBLE_ADMISSIONS,
        )

        assertFalse(
            PdfHighQualityTilePressurePolicy.shouldRecover(
                state = readyByCount,
                requiredScale = 4f,
                nowUptimeMs = 1_000L + PdfHighQualityTilePressurePolicy.RECOVERY_COOLDOWN_MS - 1L,
            ),
        )
    }

    @Test
    fun cooldownWithoutEnoughAdmissionsDoesNotRecover() {
        val state = recordAdmissions(
            pressure(lastPressureUptimeMs = 1_000L),
            PdfHighQualityTilePressurePolicy.REQUIRED_SUCCESSFUL_VISIBLE_ADMISSIONS - 1,
        )

        assertFalse(
            PdfHighQualityTilePressurePolicy.shouldRecover(
                state = state,
                requiredScale = 4f,
                nowUptimeMs = 1_000L + PdfHighQualityTilePressurePolicy.RECOVERY_COOLDOWN_MS,
            ),
        )
    }

    @Test
    fun enoughAdmissionsAfterCooldownAllowsRecovery() {
        val state = recordAdmissions(
            pressure(lastPressureUptimeMs = 1_000L),
            PdfHighQualityTilePressurePolicy.REQUIRED_SUCCESSFUL_VISIBLE_ADMISSIONS,
        )

        assertTrue(
            PdfHighQualityTilePressurePolicy.shouldRecover(
                state = state,
                requiredScale = 4f,
                nowUptimeMs = 1_000L + PdfHighQualityTilePressurePolicy.RECOVERY_COOLDOWN_MS,
            ),
        )
    }

    @Test
    fun scaleChangeCreatesFreshPressureAndDropsAdmissionProgress() {
        val previous = recordAdmissions(pressure(), 3)

        val changed = PdfHighQualityTilePressurePolicy.recordPressure(
            previous = previous,
            requiredScale = 5f,
            childCeilingPx = 384,
            nowUptimeMs = 2_000L,
        )

        assertEquals(5f.toBits(), changed.requiredScaleBits)
        assertEquals(384, changed.ceilingPx)
        assertEquals(0, changed.successfulVisibleAdmissions)
        assertFalse(
            PdfHighQualityTilePressurePolicy.shouldRecover(
                state = previous,
                requiredScale = 5f,
                nowUptimeMs = Long.MAX_VALUE,
            ),
        )
    }

    @Test
    fun mismatchedScaleAdmissionDropsPreviousPressureState() {
        assertNull(
            PdfHighQualityTilePressurePolicy.recordVisibleAdmission(
                previous = pressure(),
                requiredScale = 5f,
            ),
        )
    }

    @Test
    fun admissionCountIsCappedAtRecoveryThreshold() {
        val state = recordAdmissions(pressure(), 20)

        assertEquals(
            PdfHighQualityTilePressurePolicy.REQUIRED_SUCCESSFUL_VISIBLE_ADMISSIONS,
            state.successfulVisibleAdmissions,
        )
    }

    private fun pressure(
        ceilingPx: Int = 256,
        lastPressureUptimeMs: Long = 1_000L,
    ) = PdfHighQualityTilePressureState(
        requiredScaleBits = 4f.toBits(),
        ceilingPx = ceilingPx,
        lastPressureUptimeMs = lastPressureUptimeMs,
        successfulVisibleAdmissions = 0,
    )

    private fun recordAdmissions(
        initial: PdfHighQualityTilePressureState,
        count: Int,
    ): PdfHighQualityTilePressureState {
        var state: PdfHighQualityTilePressureState? = initial
        repeat(count) {
            state = PdfHighQualityTilePressurePolicy.recordVisibleAdmission(state, 4f)
        }
        return requireNotNull(state)
    }
}
