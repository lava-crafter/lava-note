// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

internal data class PdfEffectiveRenderSize(
    val scale: Float,
    val widthPx: Int,
    val heightPx: Int,
)

/** Resolves the minimum render scale that can satisfy the current display scale. */
internal object PdfRenderScalePolicy {
    private const val SCALE_STEP = 0.25f
    private const val MINIMUM_TARGET_SCALE = 1f
    const val MAX_RENDER_DIMENSION = 8192

    fun targetScale(displayScale: Float): Float {
        val target = max(displayScale.coerceAtLeast(0.001f), MINIMUM_TARGET_SCALE)
        return ceil(target / SCALE_STEP) * SCALE_STEP
    }

    fun fitWholePage(
        pageWidthPoints: Float,
        pageHeightPoints: Float,
        requestedScale: Float,
        maxDimension: Int = MAX_RENDER_DIMENSION,
    ): PdfEffectiveRenderSize {
        val widthPoints = pageWidthPoints.coerceAtLeast(0.001f)
        val heightPoints = pageHeightPoints.coerceAtLeast(0.001f)
        val safeRequestedScale = requestedScale.coerceAtLeast(0.001f)
        val dimensionLimit = maxDimension.coerceAtLeast(1).toFloat()
        val effectiveScale = min(
            safeRequestedScale,
            min(dimensionLimit / widthPoints, dimensionLimit / heightPoints),
        ).coerceAtLeast(0.001f)
        return PdfEffectiveRenderSize(
            scale = effectiveScale,
            widthPx = ceil(widthPoints * effectiveScale).toInt().coerceIn(1, maxDimension.coerceAtLeast(1)),
            heightPx = ceil(heightPoints * effectiveScale).toInt().coerceIn(1, maxDimension.coerceAtLeast(1)),
        )
    }
}
