// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.content.Context
import android.content.res.Configuration
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.math.MathCalculationStatus

/**
 * Words the canvas math renderers draw (screen, thumbnails and PNG/PDF), resolved from the context
 * that owns the drawing so they follow the app language. [Fallback] is only for drawing without a
 * context (JVM tests).
 */
class MathRenderText(
    private val statuses: Map<MathCalculationStatus, String>,
    private val staleResultPattern: String,
    private val approximationPattern: String,
    val pending: String,
    val stale: String,
    val sourceMissing: String,
    /** P7-B4: a curve the installed math plugin cannot draw (no math2/7). */
    val curveUnsupported: String = "Curves need a newer math plugin",
) {
    fun status(status: MathCalculationStatus): String = statuses.getValue(status)
    fun staleResult(label: String): String = staleResultPattern.format(label)
    fun approximation(value: String): String = approximationPattern.format(value)

    companion object {
        val Fallback = MathRenderText(
            statuses = MathCalculationStatus.entries.associateWith { it.name.lowercase().replaceFirstChar(Char::uppercase) },
            staleResultPattern = "Old result · %1\$s",
            approximationPattern = "Approx. ≈ %1\$s",
            pending = "Calculation pending",
            stale = "Result out of date",
            sourceMissing = "Math source missing",
        )

        @Volatile private var cached: Pair<Configuration, MathRenderText>? = null

        fun of(context: Context): MathRenderText {
            val configuration = context.resources.configuration
            cached?.let { (key, text) -> if (key == configuration) return text }
            val text = MathRenderText(
                statuses = mapOf(
                    MathCalculationStatus.EXACT to context.getString(R.string.math_result_exact),
                    MathCalculationStatus.APPROXIMATE to context.getString(R.string.math_result_approximate),
                    MathCalculationStatus.UNDEFINED to context.getString(R.string.math_result_undefined),
                    MathCalculationStatus.UNSUPPORTED to context.getString(R.string.math_result_unsupported),
                    MathCalculationStatus.UNEVALUATED to context.getString(R.string.math_result_unevaluated),
                    MathCalculationStatus.TIMEOUT to context.getString(R.string.math_result_timeout),
                ),
                staleResultPattern = context.getString(R.string.math_result_stale),
                approximationPattern = context.getString(R.string.math_result_approximation),
                pending = context.getString(R.string.math_render_pending),
                stale = context.getString(R.string.math_render_stale),
                sourceMissing = context.getString(R.string.math_render_source_missing),
                curveUnsupported = context.getString(R.string.math_curve_needs_plugin_update),
            )
            cached = Configuration(configuration) to text
            return text
        }
    }
}
