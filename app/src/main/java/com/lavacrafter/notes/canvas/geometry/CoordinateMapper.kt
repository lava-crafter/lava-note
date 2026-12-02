// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.geometry

import android.graphics.PointF
import android.graphics.RectF

internal object CoordinateMapper {
    fun documentToPageLocal(point: PointF, pageRect: RectF): PointF {
        return PointF(point.x - pageRect.left, point.y - pageRect.top)
    }

    fun pageLocalToDocument(point: PointF, pageRect: RectF): PointF {
        return PointF(point.x + pageRect.left, point.y + pageRect.top)
    }

    fun documentRectToPageLocal(rect: RectF, pageRect: RectF): RectF {
        return RectF(
            rect.left - pageRect.left,
            rect.top - pageRect.top,
            rect.right - pageRect.left,
            rect.bottom - pageRect.top,
        )
    }

    fun pageLocalRectToDocument(rect: RectF, pageRect: RectF): RectF {
        return RectF(
            rect.left + pageRect.left,
            rect.top + pageRect.top,
            rect.right + pageRect.left,
            rect.bottom + pageRect.top,
        )
    }
}
