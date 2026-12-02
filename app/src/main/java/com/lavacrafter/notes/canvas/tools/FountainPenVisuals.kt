// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.tools

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.sqrt

/** Maps canvas stroke widths to a compact, distinguishable toolbar sample. */
internal fun fountainPenStatusStrokeWidth(size: Float): Dp {
    val normalized = ((size.coerceIn(1f, 30f) - 1f) / 29f)
    return (1.5f + sqrt(normalized) * 3.5f).dp
}
