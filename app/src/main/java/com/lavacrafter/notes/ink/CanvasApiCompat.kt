// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.Region
import android.os.Build

// minSdk is 24: Canvas.quickReject(RectF) is API 30 and Canvas.clipOutRect(RectF) is API 26.
// Calling either directly throws NoSuchMethodError on older devices.

/** Same native check on every API level; the EdgeType argument is ignored by the platform. */
@Suppress("DEPRECATION")
internal fun Canvas.quickRejectCompat(rect: RectF): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) quickReject(rect) else quickReject(rect, Canvas.EdgeType.BW)

@Suppress("DEPRECATION")
internal fun Canvas.clipOutRectCompat(rect: RectF) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) clipOutRect(rect) else clipRect(rect, Region.Op.DIFFERENCE)
}
