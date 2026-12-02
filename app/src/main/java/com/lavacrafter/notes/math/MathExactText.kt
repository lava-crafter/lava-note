// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import com.lavacrafter.notes.data.math.MathCalculation
import com.lavacrafter.notes.data.math.MathCalculationStatus
import com.lavacrafter.notes.data.math.MathOperator
import com.lavacrafter.notes.data.math.MathValueKind
import com.lavacrafter.notes.data.math.MathValueNode

/**
 * Plain-text typesetting of an exact value for single-line labels (e.g. "2√2", "√3/2", "8π").
 * This only formats the structure the plugin returned; it never simplifies or evaluates it.
 */
internal fun MathValueNode.displayText(): String = render(this).text

/** Exact label text, or null when the value is not exact (labels then keep their decimal). */
internal fun MathCalculation.exactDisplayText(): String? =
    value?.takeIf { status == MathCalculationStatus.EXACT }?.displayText()

private class Rendered(val text: String, val precedence: Int, val negative: Boolean = false)

private const val SUM = 1
private const val PRODUCT = 2
private const val POWER = 3
private const val ATOM = 4

private fun wrap(item: Rendered, minimum: Int) = if (item.precedence < minimum) "(${item.text})" else item.text

private fun render(node: MathValueNode): Rendered = when (node.kind) {
    MathValueKind.INTEGER -> Rendered(node.text, if (node.text.startsWith("-")) SUM else ATOM, node.text.startsWith("-"))
    MathValueKind.DECIMAL -> Rendered(node.text, if (node.text.startsWith("-")) SUM else ATOM, node.text.startsWith("-"))
    MathValueKind.RATIONAL -> Rendered("${node.text}/${node.denominator}", PRODUCT, node.text.startsWith("-"))
    MathValueKind.SYMBOL -> Rendered(when (node.text) { "Pi" -> "π"; "E" -> "e"; else -> node.text }, ATOM)
    MathValueKind.APPLY -> when (node.operator!!) {
        MathOperator.PLUS -> {
            val terms = node.arguments.map(::render)
            val text = StringBuilder(terms.first().text)
            for (term in terms.drop(1)) {
                if (term.negative) text.append(" − ").append(term.text.removePrefix("-"))
                else text.append(" + ").append(wrap(term, SUM))
            }
            Rendered(text.toString(), SUM, terms.first().negative)
        }
        MathOperator.TIMES -> product(node.arguments)
        MathOperator.POWER -> {
            val base = node.arguments[0]; val exponent = node.arguments[1]
            when {
                exponent.kind == MathValueKind.INTEGER && exponent.text == "-1" -> Rendered("1/${wrap(render(base), ATOM)}", PRODUCT)
                exponent.kind == MathValueKind.RATIONAL && exponent.text == "-1" && exponent.denominator == "2" ->
                    Rendered("1/√${wrap(render(base), ATOM)}", PRODUCT)
                else -> Rendered("${wrap(render(base), ATOM)}^${wrap(render(exponent), ATOM)}", POWER)
            }
        }
        MathOperator.SQRT -> Rendered("√${wrap(render(node.arguments[0]), ATOM)}", ATOM)
        MathOperator.ABS -> Rendered("|${render(node.arguments[0]).text}|", ATOM)
        MathOperator.LOG -> if (node.arguments.size == 2)
            Rendered("log_${wrap(render(node.arguments[0]), ATOM)}(${render(node.arguments[1]).text})", ATOM)
        else Rendered("ln(${render(node.arguments[0]).text})", ATOM)
        else -> Rendered("${node.operator.name.lowercase()}(${render(node.arguments[0]).text})", ATOM)
    }
}

/** Coefficient first ("2√2", "-3π"), a rational coefficient as a trailing denominator ("√3/2", "3π/4"). */
private fun product(arguments: List<MathValueNode>): Rendered {
    val coefficient = arguments.firstOrNull()?.takeIf { it.kind == MathValueKind.INTEGER || it.kind == MathValueKind.RATIONAL }
    val rest = if (coefficient != null) arguments.drop(1) else arguments
    val factors = rest.map(::render).joinToString("·") { wrap(it, PRODUCT) }.ifEmpty { "1" }
        .replace("·√", "√").replace("·π", "π")
    if (coefficient == null) return Rendered(factors, PRODUCT)
    val numerator = coefficient.text
    val negative = numerator.startsWith("-")
    val magnitude = numerator.removePrefix("-")
    val head = when (magnitude) { "1" -> factors; else -> magnitude + factors }
    val text = (if (negative) "-" else "") + head + if (coefficient.kind == MathValueKind.RATIONAL) "/${coefficient.denominator}" else ""
    return Rendered(text, PRODUCT, negative)
}

/** Marks approximate decimals in labels. */
internal const val APPROXIMATE_MARK = "≈"

/**
 * A decimal label for [value]: marked [APPROXIMATE_MARK] when [approximate] (Core said so) or when
 * the shown digits are rounded and so do not equal the stored value.
 */
internal fun approximateLabelText(value: Double, decimalPlaces: Int, approximate: Boolean = false): String {
    val decimal = MathNumberFormatter.format(value, decimalPlaces)
    val rounded = value.isFinite() && decimal.toDoubleOrNull() != value
    return if (approximate || rounded) "$APPROXIMATE_MARK$decimal" else decimal
}

/**
 * The label text for field [key] of this object: its exact value while that is valid, otherwise
 * the decimal of [value], marked when it is approximate.
 */
internal fun GeoObject.fieldLabelText(key: String, value: Double, decimalPlaces: Int): String {
    val known = exactValue(key)
    known?.exactDisplayText()?.let { return it }
    return approximateLabelText(value, decimalPlaces, approximate = known != null)
}
