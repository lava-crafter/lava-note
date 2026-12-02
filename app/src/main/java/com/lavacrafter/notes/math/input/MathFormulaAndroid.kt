// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.input

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface

/** Serif metrics for [MathFormulaLayout]; italic for variables. */
class PaintMathMetrics(private val regular: Typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL),
    private val italic: Typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)) : MathTextMetrics {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun paint(size: Float, italic: Boolean) = paint.apply { textSize = size; typeface = if (italic) this@PaintMathMetrics.italic else regular }
    override fun width(text: String, size: Float, italic: Boolean) = paint(size, italic).measureText(text)
    override fun ascent(size: Float) = -paint(size, false).fontMetrics.ascent
    override fun descent(size: Float) = paint(size, false).fontMetrics.descent
    fun typeface(italic: Boolean) = if (italic) this.italic else regular
}

/** Draws the layout with its baseline at ([x], [baseline]); muted ink for `otherwise` and empty slots. */
fun MathFormulaLayout.draw(canvas: Canvas, x: Float, baseline: Float, metrics: PaintMathMetrics, color: Int, mutedColor: Int,
    paint: Paint = Paint(Paint.ANTI_ALIAS_FLAG), placeholderColor: Int = (mutedColor and 0xFFFFFF) or ((mutedColor ushr 24) * 30 / 100 shl 24)) {
    val path = Path()
    for (op in ops) when (op) {
        is MathDrawOp.Text -> {
            paint.style = Paint.Style.FILL
            paint.textSize = op.size
            paint.typeface = metrics.typeface(op.italic)
            paint.color = if (op.ink == MathInk.MUTED) mutedColor else color
            canvas.drawText(op.text, x + op.x, baseline + op.baseline, paint)
        }
        is MathDrawOp.Stroke -> {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = op.width
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            paint.color = color
            path.rewind()
            path.moveTo(x + op.points[0], baseline + op.points[1])
            for (i in 2 until op.points.size step 2) path.lineTo(x + op.points[i], baseline + op.points[i + 1])
            canvas.drawPath(path, paint)
        }
        is MathDrawOp.Placeholder -> {
            // P8-4: an empty slot is a translucent shade (not an outline); its alpha comes with the colour.
            paint.style = Paint.Style.FILL
            paint.color = placeholderColor
            val corner = (op.bottom - op.top) * .14f
            canvas.drawRoundRect(x + op.left, baseline + op.top, x + op.right, baseline + op.bottom, corner, corner, paint)
        }
    }
}
