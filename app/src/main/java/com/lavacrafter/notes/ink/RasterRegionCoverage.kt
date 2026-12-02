// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import com.lavacrafter.notes.performance.QualityRect

/** A bounded geometric check, independent of target keys/bucket identities. */
internal fun rasterRegionsCover(region: QualityRect, coverage: List<QualityRect>): Boolean {
    if (!region.valid) return false
    var missing = listOf(region)
    for (rect in coverage) {
        missing = missing.flatMap { it.subtract(rect) }
        if (missing.isEmpty()) return true
        if (missing.size > 16_384) return false // Unknown is not complete coverage.
    }
    return false
}
