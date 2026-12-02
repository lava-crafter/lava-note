// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import com.lavacrafter.notes.ink.pdf.PdfPageTileRect
import com.lavacrafter.notes.performance.QualityRect
import com.lavacrafter.notes.performance.toQualityRect

/** Query integer clip bounds in device space BEFORE projecting to local floats.
 * Direct local getClipBounds rounds after inverse scale (e.g. 2560/6.75 becomes
 * 379), falsely losing a real strip of content. Query-only save/reset/restore
 * leaves the actual drawing matrix and clip untouched. Capture once per page.
 * Arbitrary external path clips/fractional device-space edges remain uncertified.
 */
@Suppress("DEPRECATION")
internal fun pdfCanvasClipBounds(canvas: Canvas): QualityRect? {
    val transform = Matrix()
    canvas.getMatrix(transform)
    val inverse = Matrix()
    if (!transform.rectStaysRect() || !transform.invert(inverse)) return null
    val clip = Rect()
    val save = canvas.save()
    val found = try {
        canvas.setMatrix(null)
        canvas.getClipBounds(clip)
    } finally { canvas.restoreToCount(save) }
    if (!found) return null
    val local = RectF(clip)
    inverse.mapRect(local)
    return local.toQualityRect().takeIf { it.valid }
}

/** Page-local contributions, not a whole-key assertion. Rectangular holes are
 * subtracted explicitly; see pdfCanvasClipBounds for the outer-clip contract.
 * Fragment overflow provides no replacement proof rather than an optimistic union.
 */
internal fun pdfClippedDrawRegions(canvas: Canvas, destination: RectF, page: RectF,
                                 excluded: List<PdfPageTileRect>): List<QualityRect> =
    pdfClippedDrawRegions(pdfCanvasClipBounds(canvas), destination, page, excluded)

internal fun pdfClippedDrawRegions(clip: QualityRect?, destination: RectF, page: RectF,
                                 excluded: List<PdfPageTileRect>): List<QualityRect> {
    val visible = clip?.let { destination.toQualityRect().intersect(it) } ?: return emptyList()
    var regions = listOf(QualityRect(visible.left - page.left, visible.top - page.top,
        visible.right - page.left, visible.bottom - page.top))
    for (cut in excluded) {
        regions = regions.flatMap { it.subtract(QualityRect(cut.left.toDouble(), cut.top.toDouble(),
            cut.right.toDouble(), cut.bottom.toDouble())) }
        if (regions.size > 256) return emptyList()
    }
    return regions
}
