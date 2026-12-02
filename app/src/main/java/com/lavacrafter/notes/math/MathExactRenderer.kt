// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.lavacrafter.notes.data.math.*
import kotlin.math.max
import kotlin.math.min

internal class MathExactRenderer {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        color = 0xFF702090.toInt()
    }
    private data class Box(val width: Float, val height: Float, val baseline: Float,
        val draw: (Canvas, Float, Float) -> Unit)

    fun draw(canvas: Canvas, result: MathCalculation, stale: Boolean, bounds: RectF, zoom: Float, rotation: Float,
        words: MathRenderText) {
        val viewZoom = zoom.coerceAtLeast(.001f)
        val size = 26f
        val value = result.value?.let { layout(it, size) }
        val status = words.status(result.status)
        val heading = text(if (stale) words.staleResult(status) else status, size * .55f)
        val approximation = result.approximation?.let { text(words.approximation(it), size * .5f) }
        val gap = size * .25f
        val width = max(heading.width, max(value?.width ?: 0f, approximation?.width ?: 0f))
        val height = heading.height + gap + (value?.height ?: 0f) +
            (approximation?.let { gap + it.height } ?: 0f)
        val scale = min(1f, min((bounds.width() * viewZoom - 16f) / width.coerceAtLeast(1f),
            bounds.height() * viewZoom * .45f / height.coerceAtLeast(1f))).coerceAtLeast(.001f)
        val saved = canvas.save()
        canvas.rotate(rotation, bounds.centerX(), bounds.centerY())
        canvas.translate(bounds.left + 8f / viewZoom, bounds.top + 8f / viewZoom)
        canvas.scale(1f / viewZoom, 1f / viewZoom)
        canvas.scale(scale, scale)
        val background = Paint().apply { color = 0xEEFFFFFF.toInt() }
        canvas.drawRect(-gap, -gap, width + gap, height + gap, background)
        paint.alpha = if (stale) 140 else 255
        var y = 0f
        heading.draw(canvas, 0f, y); y += heading.height + gap
        value?.let { it.draw(canvas, 0f, y); y += it.height + gap }
        approximation?.draw?.invoke(canvas, 0f, y)
        canvas.restoreToCount(saved)
    }

    private fun text(value: String, size: Float): Box {
        paint.textSize = size
        val metrics = paint.fontMetrics
        return Box(paint.measureText(value), metrics.descent - metrics.ascent, -metrics.ascent) { canvas, x, y ->
            paint.textSize = size
            canvas.drawText(value, x, y - metrics.ascent, paint)
        }
    }
    private fun row(boxes: List<Box>): Box {
        val baseline = boxes.maxOf { it.baseline }
        val height = baseline + boxes.maxOf { it.height - it.baseline }
        return Box(boxes.sumOf { it.width.toDouble() }.toFloat(), height, baseline) { canvas, x, y ->
            var left = x
            boxes.forEach { it.draw(canvas, left, y + baseline - it.baseline); left += it.width }
        }
    }
    private fun layout(node: MathValueNode, size: Float): Box = when (node.kind) {
        MathValueKind.INTEGER, MathValueKind.DECIMAL -> text(node.text, size)
        MathValueKind.SYMBOL -> text(if (node.text == "Pi") "π" else node.text, size)
        MathValueKind.RATIONAL -> {
            val top = text(node.text, size * .8f); val bottom = text(node.denominator, size * .8f)
            val gap = size * .12f; val width = max(top.width, bottom.width) + size * .3f
            Box(width, top.height + bottom.height + gap * 2f, top.height + gap + size * .2f) { canvas, x, y ->
                top.draw(canvas, x + (width - top.width) / 2, y)
                paint.strokeWidth = size * .045f
                canvas.drawLine(x, y + top.height + gap, x + width, y + top.height + gap, paint)
                bottom.draw(canvas, x + (width - bottom.width) / 2, y + top.height + gap * 2)
            }
        }
        MathValueKind.APPLY -> {
            val children = node.arguments.map { layout(it, size) }
            when (node.operator) {
                MathOperator.SQRT -> {
                    val body = children.single(); val radical = text("√", max(size, body.height * .9f)); val gap = size * .1f
                    val content = row(listOf(radical, body))
                    Box(content.width + gap, content.height + gap, content.baseline + gap) { canvas, x, y ->
                        content.draw(canvas, x, y + gap)
                        paint.strokeWidth = size * .04f
                        canvas.drawLine(x + radical.width, y + gap, x + content.width, y + gap, paint)
                    }
                }
                MathOperator.PLUS, MathOperator.TIMES -> row(buildList {
                    children.forEachIndexed { index, child ->
                        if (index > 0) add(text(if (node.operator == MathOperator.PLUS) " + " else " · ", size))
                        val nestedSum = node.operator == MathOperator.TIMES && node.arguments[index].operator == MathOperator.PLUS
                        if (nestedSum) add(text("(", size))
                        add(child)
                        if (nestedSum) add(text(")", size))
                    }
                })
                MathOperator.POWER -> row(listOf(text("(", size), children[0], text(")^(", size), children[1], text(")", size)))
                else -> row(buildList {
                    add(text("${node.operator!!.name.lowercase()}(", size))
                    children.forEachIndexed { i, child -> if (i > 0) add(text(", ", size)); add(child) }
                    add(text(")", size))
                })
            }
        }
    }
}
