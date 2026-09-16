package com.lavacrafter.notes.math
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/


import net.objecthunter.exp4j.Expression
import net.objecthunter.exp4j.ExpressionBuilder
import java.math.BigDecimal
import net.objecthunter.exp4j.function.Function

data class ParsedGraphInput(
    val expression: String,
    val variableName: String,
    val orientation: GraphOrientation
)

data class MathNumericValue(
    val doubleValue: Double,
    val renderFloat: Float,
)

fun editableMathDouble(value: Double): String {
    return if (value.isFinite()) {
        BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
    } else {
        value.toString()
    }
}

const val MAX_MATH_DOCUMENT_COORDINATE = 100_000_000.0

private val builtInFunctionNames = setOf(
    "sin",
    "cos",
    "tan",
    "asin",
    "acos",
    "atan",
    "sinh",
    "cosh",
    "tanh",
    "abs",
    "sqrt",
    "log",
    "ln",
    "exp",
    "floor",
    "ceil",
    "round",
    "min",
    "max"
)

private val customFunctions = listOf(
    object : Function("sec", 1) {
        override fun apply(vararg args: Double): Double {
            return 1.0 / kotlin.math.cos(args[0])
        }
    },
    object : Function("csc", 1) {
        override fun apply(vararg args: Double): Double {
            return 1.0 / kotlin.math.sin(args[0])
        }
    },
    object : Function("cot", 1) {
        override fun apply(vararg args: Double): Double {
            return 1.0 / kotlin.math.tan(args[0])
        }
    },
    object : Function("min", 2) {
        override fun apply(vararg args: Double): Double {
            return kotlin.math.min(args[0], args[1])
        }
    },
    object : Function("max", 2) {
        override fun apply(vararg args: Double): Double {
            return kotlin.math.max(args[0], args[1])
        }
    },
    object : Function("round", 1) {
        override fun apply(vararg args: Double): Double {
            return kotlin.math.round(args[0])
        }
    }
)

private val customFunctionNames = customFunctions.map { it.name.lowercase() }.toSet()
private val knownFunctions = builtInFunctionNames + customFunctionNames

fun parseGraphInput(rawInput: String, defaultVariableName: String = "x"): ParsedGraphInput {
    val trimmed = rawInput.trim()
    if (trimmed.isEmpty()) {
        return ParsedGraphInput("0", defaultVariableName, GraphOrientation.Y_OF_X)
    }

    val normalizedEquation = stripMathDelimiters(trimmed)
    val splitIndex = normalizedEquation.indexOf('=').takeIf { it > 0 && it < normalizedEquation.lastIndex }
    if (splitIndex != null) {
        val left = normalizedEquation.substring(0, splitIndex).trim()
        val right = normalizedEquation.substring(splitIndex + 1).trim()
        val leftKey = left.lowercase().replace(" ", "")
        return when {
            leftKey == "y" || leftKey == "f(x)" || leftKey == "y(x)" -> {
                ParsedGraphInput(normalizeMathExpression(right, defaultVariableName), "x", GraphOrientation.Y_OF_X)
            }
            leftKey == "x" || leftKey == "f(y)" || leftKey == "x(y)" -> {
                ParsedGraphInput(normalizeMathExpression(right, "y"), "y", GraphOrientation.X_OF_Y)
            }
            else -> ParsedGraphInput(normalizeMathExpression(normalizedEquation, defaultVariableName), defaultVariableName, GraphOrientation.Y_OF_X)
        }
    }

    return ParsedGraphInput(normalizeMathExpression(normalizedEquation, defaultVariableName), defaultVariableName, GraphOrientation.Y_OF_X)
}

fun normalizeMathExpression(rawInput: String, variableName: String = "x"): String {
    var expression = stripMathDelimiters(rawInput.trim())
    if (expression.isEmpty()) {
        return "0"
    }

    expression = replaceLatexOperatorNames(expression)
    expression = replaceLatexAbsoluteValue(expression)
    expression = replaceLatexFiniteSums(expression, variableName)
    expression = replaceLatexLogWithBase(expression, variableName)
    expression = replaceLatexFractions(expression)
    expression = replaceLatexSqrt(expression)
    expression = expression.replace("\\left", "")
    expression = expression.replace("\\right", "")
    expression = expression.replace("\\cdot", "*")
    expression = expression.replace("\\times", "*")
    expression = expression.replace("\\div", "/")
    expression = expression.replace('×', '*')
    expression = expression.replace('·', '*')
    expression = expression.replace('÷', '/')
    expression = expression.replace("\\pi", "pi")
    expression = expression.replace("\\e", "e")
    expression = expression.replace("\\ln", "ln")
    expression = expression.replace("\\sin", "sin")
    expression = expression.replace("\\cos", "cos")
    expression = expression.replace("\\tan", "tan")
    expression = expression.replace("\\cot", "cot")
    expression = expression.replace("\\sec", "sec")
    expression = expression.replace("\\csc", "csc")
    expression = expression.replace("\\asin", "asin")
    expression = expression.replace("\\acos", "acos")
    expression = expression.replace("\\atan", "atan")
    expression = expression.replace("\\abs", "abs")
    expression = expression.replace("\\log", "log")
    expression = expression.replace("\\exp", "exp")
    expression = expression.replace('^', '^')
    expression = expression.replace('{', '(')
    expression = expression.replace('}', ')')
    expression = expression.replace(Regex("\\s+"), "")
    expression = insertImplicitMultiplication(expression, variableName)
    expression = normalizeConstants(expression)
    return expression.ifBlank { "0" }
}

fun buildExpression(expression: String, variableName: String): Expression? {
    if (expression.isBlank()) {
        return null
    }
    return try {
        ExpressionBuilder(expression)
            .variable(variableName)
            .functions(customFunctions)
            .build()
    } catch (_: Throwable) {
        null
    }
}

fun evaluateExpression(expression: Expression, variableName: String, value: Double): Double? {
    return try {
        expression.setVariable(variableName, value)
        expression.evaluate().takeIf { it.isFinite() }
    } catch (_: Throwable) {
        null
    }
}

fun evaluateMathConstant(rawInput: String): Double? {
    val stripped = stripMathDelimiters(rawInput.trim())
    if (stripped.isBlank() || '=' in stripped) return null
    val normalized = normalizeMathExpression(stripped, "__constant__")
    if (Regex("[A-Za-z_]").containsMatchIn(normalized.replace(Regex("(?i)(sin|cos|tan|asin|acos|atan|sinh|cosh|tanh|abs|sqrt|log|ln|exp|floor|ceil|round|min|max|sec|csc|cot)"), ""))) {
        return null
    }
    return try {
        ExpressionBuilder(normalized)
            .functions(customFunctions)
            .build()
            .evaluate()
            .takeIf { it.isFinite() }
    } catch (_: Throwable) {
        null
    }
}

fun evaluateMathInteger(rawInput: String, minimum: Int = Int.MIN_VALUE): Int? {
    val value = evaluateMathConstant(rawInput) ?: return null
    val rounded = kotlin.math.round(value)
    if (kotlin.math.abs(value - rounded) > 1e-10 || rounded < minimum || rounded > Int.MAX_VALUE) return null
    return rounded.toInt()
}

fun parseMathNumericValue(
    rawInput: String,
    allowedRange: ClosedFloatingPointRange<Double>? = null,
): MathNumericValue? {
    val doubleValue = evaluateMathConstant(rawInput)?.takeIf(Double::isFinite) ?: return null
    if (allowedRange != null && doubleValue !in allowedRange) return null
    val renderFloat = doubleValue.toFloat().takeIf(Float::isFinite) ?: return null
    return MathNumericValue(doubleValue, renderFloat)
}

fun parseMathCoordinate(rawInput: String): MathNumericValue? =
    parseMathNumericValue(rawInput, -MAX_MATH_DOCUMENT_COORDINATE..MAX_MATH_DOCUMENT_COORDINATE)

fun parseMathPoint(xInput: String, yInput: String): MathPoint? {
    val x = parseMathCoordinate(xInput) ?: return null
    val y = parseMathCoordinate(yInput) ?: return null
    return MathPoint(x.doubleValue, y.doubleValue)
}

private fun stripMathDelimiters(input: String): String {
    var result = input.trim()
    if (result.startsWith("$") && result.endsWith("$") && result.length > 1) {
        result = result.substring(1, result.lastIndex)
    }
    if (result.startsWith("\\(") && result.endsWith("\\)")) {
        result = result.substring(2, result.length - 2)
    }
    if (result.startsWith("\\[") && result.endsWith("\\]")) {
        result = result.substring(2, result.length - 2)
    }
    return result.trim()
}

private fun normalizeConstants(input: String): String {
    return input
        .replace(Regex("(?<![A-Za-z_])pi(?![A-Za-z_])"), "(3.141592653589793)")
        .replace(Regex("(?<![A-Za-z_])e(?![A-Za-z_])"), "(2.718281828459045)")
}

private fun insertImplicitMultiplication(input: String, variableName: String): String {
    val tokens = tokenizeExpression(input)
    if (tokens.isEmpty()) {
        return input
    }

    val builder = StringBuilder()
    tokens.forEachIndexed { index, token ->
        if (index > 0 && needsImplicitMultiplication(tokens[index - 1], token, variableName)) {
            builder.append('*')
        }
        builder.append(normalizeNumericToken(token, variableName))
    }
    return builder.toString()
}

private fun normalizeNumericToken(token: String, variableName: String): String {
    if (classifyToken(token, variableName) != TokenType.NUMBER || (!token.contains('e') && !token.contains('E'))) {
        return token
    }
    val value = token.toDoubleOrNull()?.takeIf(Double::isFinite) ?: return "__invalid_numeric_literal__"
    return editableMathDouble(value)
}

private fun needsImplicitMultiplication(previousToken: String, nextToken: String, variableName: String): Boolean {
    val previousType = classifyToken(previousToken, variableName)
    val nextType = classifyToken(nextToken, variableName)
    if (previousType == TokenType.FUNCTION && nextType == TokenType.OPEN_PAREN) {
        return false
    }
    return when (previousType) {
        TokenType.NUMBER, TokenType.IDENTIFIER, TokenType.CLOSE_PAREN -> nextType == TokenType.NUMBER || nextType == TokenType.IDENTIFIER || nextType == TokenType.OPEN_PAREN
        TokenType.FUNCTION -> nextType == TokenType.NUMBER || nextType == TokenType.IDENTIFIER
        else -> false
    }
}

private enum class TokenType {
    NUMBER,
    IDENTIFIER,
    FUNCTION,
    OPEN_PAREN,
    CLOSE_PAREN,
    OPERATOR,
    COMMA,
    OTHER
}

private fun classifyToken(token: String, variableName: String): TokenType {
    return when {
        token == "(" -> TokenType.OPEN_PAREN
        token == ")" -> TokenType.CLOSE_PAREN
        token == "," -> TokenType.COMMA
        token in listOf("+", "-", "*", "/", "^") -> TokenType.OPERATOR
        token.matches(Regex("^(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?$")) -> TokenType.NUMBER
        token.matches(Regex("^[A-Za-z_][A-Za-z0-9_]*$")) && token.lowercase() in knownFunctions -> TokenType.FUNCTION
        token.matches(Regex("^[A-Za-z_][A-Za-z0-9_]*$")) || token == variableName -> TokenType.IDENTIFIER
        else -> TokenType.OTHER
    }
}

private fun tokenizeExpression(input: String): List<String> {
    val tokens = mutableListOf<String>()
    var index = 0
    while (index < input.length) {
        val current = input[index]
        when {
            current.isWhitespace() -> index += 1
            current.isDigit() || current == '.' -> {
                val start = index
                index += 1
                while (index < input.length) {
                    val next = input[index]
                    if (next.isDigit() || next == '.') {
                        index += 1
                    } else {
                        break
                    }
                }
                if (index < input.length && (input[index] == 'e' || input[index] == 'E')) {
                    var exponentEnd = index + 1
                    if (exponentEnd < input.length && (input[exponentEnd] == '+' || input[exponentEnd] == '-')) {
                        exponentEnd += 1
                    }
                    val exponentDigitsStart = exponentEnd
                    while (exponentEnd < input.length && input[exponentEnd].isDigit()) {
                        exponentEnd += 1
                    }
                    if (exponentEnd > exponentDigitsStart) {
                        index = exponentEnd
                    }
                }
                tokens += input.substring(start, index)
            }
            current.isLetter() || current == '_' -> {
                val start = index
                index += 1
                while (index < input.length) {
                    val next = input[index]
                    if (next.isLetterOrDigit() || next == '_') {
                        index += 1
                    } else {
                        break
                    }
                }
                tokens += input.substring(start, index)
            }
            current == '(' || current == ')' || current == ',' || current == '+' || current == '-' || current == '*' || current == '/' || current == '^' -> {
                tokens += current.toString()
                index += 1
            }
            else -> {
                tokens += current.toString()
                index += 1
            }
        }
    }
    return tokens
}

private fun replaceLatexFractions(input: String): String {
    var result = input
    while (true) {
        val fractionIndex = result.indexOf("\\frac")
        if (fractionIndex < 0) {
            return result
        }
        val numeratorStart = fractionIndex + 5
        val numerator = readBracedBlock(result, numeratorStart) ?: return result
        val denominator = readBracedBlock(result, numerator.nextIndex) ?: return result
        val replacement = "(${numerator.content})/(${denominator.content})"
        result = result.substring(0, fractionIndex) + replacement + result.substring(denominator.nextIndex)
    }
}

private fun replaceLatexSqrt(input: String): String {
    var result = input
    while (true) {
        val sqrtIndex = result.indexOf("\\sqrt")
        if (sqrtIndex < 0) {
            return result
        }
        var cursor = sqrtIndex + 5
        while (cursor < result.length && result[cursor].isWhitespace()) {
            cursor += 1
        }
        val degree = if (cursor < result.length && result[cursor] == '[') {
            val block = readDelimitedBlock(result, cursor, '[', ']') ?: return result
            cursor = block.nextIndex
            block.content
        } else {
            null
        }
        val argument = readBracedBlock(result, cursor) ?: return result
        val replacement = if (degree.isNullOrBlank()) {
            "sqrt(${argument.content})"
        } else {
            "((${argument.content})^(1/(${degree})))"
        }
        result = result.substring(0, sqrtIndex) + replacement + result.substring(argument.nextIndex)
    }
}

private fun replaceLatexOperatorNames(input: String): String {
    return Regex("""\\operatorname\s*\{([A-Za-z]+)\}""").replace(input) { match ->
        match.groupValues[1]
    }
}

private fun replaceLatexAbsoluteValue(input: String): String {
    var result = input
    val pairedBars = listOf("\\left|", "\\right|")
    while (true) {
        val start = result.indexOf(pairedBars[0])
        if (start < 0) {
            return result
        }
        val end = result.indexOf(pairedBars[1], start + pairedBars[0].length)
        if (end < 0) {
            return result
        }
        val content = result.substring(start + pairedBars[0].length, end)
        result = result.substring(0, start) + "abs($content)" + result.substring(end + pairedBars[1].length)
    }
}

private fun replaceLatexLogWithBase(input: String, variableName: String): String {
    var result = input
    var searchStart = 0
    while (searchStart < result.length) {
        val match = Regex("""\\?log_""").find(result, searchStart) ?: return result
        val base = readBlockOrToken(result, match.range.last + 1) ?: run {
            searchStart = match.range.last + 1
            continue
        }
        val argument = readBlockOrToken(result, base.nextIndex) ?: run {
            searchStart = base.nextIndex
            continue
        }
        val normalizedBase = normalizeMathExpression(base.content, variableName)
        val normalizedArgument = normalizeMathExpression(argument.content, variableName)
        val replacement = "((ln($normalizedArgument))/(ln($normalizedBase)))"
        result = result.substring(0, match.range.first) + replacement + result.substring(argument.nextIndex)
        searchStart = match.range.first + replacement.length
    }
    return result
}

private fun replaceLatexFiniteSums(input: String, variableName: String): String {
    var result = input
    var searchStart = 0
    while (searchStart < result.length) {
        val match = Regex("""\\sum_|sum_""").find(result, searchStart) ?: return result
        val lower = readBlockOrToken(result, match.range.last + 1) ?: run {
            searchStart = match.range.last + 1
            continue
        }
        val lowerSpec = parseSummationLowerBound(lower.content) ?: run {
            searchStart = lower.nextIndex
            continue
        }
        var cursor = lower.nextIndex
        while (cursor < result.length && result[cursor].isWhitespace()) {
            cursor += 1
        }
        if (cursor >= result.length || result[cursor] != '^') {
            searchStart = lower.nextIndex
            continue
        }
        val upper = readBlockOrToken(result, cursor + 1) ?: run {
            searchStart = cursor + 1
            continue
        }
        val body = readBlockOrToken(result, upper.nextIndex) ?: run {
            searchStart = upper.nextIndex
            continue
        }

        val startValue = evaluateConstantInteger(lowerSpec.startExpression, variableName) ?: run {
            searchStart = body.nextIndex
            continue
        }
        val endValue = evaluateConstantInteger(upper.content, variableName) ?: run {
            searchStart = body.nextIndex
            continue
        }
        val expanded = expandFiniteSum(
            indexName = lowerSpec.indexName,
            startValue = startValue,
            endValue = endValue,
            body = body.content,
            variableName = variableName
        ) ?: run {
            searchStart = body.nextIndex
            continue
        }
        result = result.substring(0, match.range.first) + expanded + result.substring(body.nextIndex)
        searchStart = match.range.first + expanded.length
    }
    return result
}

private data class BracedBlock(
    val content: String,
    val nextIndex: Int
)

private data class SummationLowerBound(
    val indexName: String,
    val startExpression: String
)

private fun readBracedBlock(input: String, startIndex: Int): BracedBlock? {
    var index = startIndex
    while (index < input.length && input[index].isWhitespace()) {
        index += 1
    }
    if (index >= input.length || input[index] != '{') {
        return null
    }

    var depth = 0
    val contentStart = index + 1
    var cursor = contentStart
    while (cursor < input.length) {
        when (input[cursor]) {
            '{' -> depth += 1
            '}' -> {
                if (depth == 0) {
                    return BracedBlock(
                        content = input.substring(contentStart, cursor),
                        nextIndex = cursor + 1
                    )
                }
                depth -= 1
            }
        }
        cursor += 1
    }
    return null
}

private fun readDelimitedBlock(input: String, startIndex: Int, openChar: Char, closeChar: Char): BracedBlock? {
    var index = startIndex
    while (index < input.length && input[index].isWhitespace()) {
        index += 1
    }
    if (index >= input.length || input[index] != openChar) {
        return null
    }

    var depth = 0
    val contentStart = index + 1
    var cursor = contentStart
    while (cursor < input.length) {
        when (input[cursor]) {
            openChar -> depth += 1
            closeChar -> {
                if (depth == 0) {
                    return BracedBlock(
                        content = input.substring(contentStart, cursor),
                        nextIndex = cursor + 1
                    )
                }
                depth -= 1
            }
        }
        cursor += 1
    }
    return null
}

private fun readBlockOrToken(input: String, startIndex: Int): BracedBlock? {
    var index = startIndex
    while (index < input.length && input[index].isWhitespace()) {
        index += 1
    }
    if (index >= input.length) {
        return null
    }
    return when (input[index]) {
        '{' -> readBracedBlock(input, index)
        '(' -> readDelimitedBlock(input, index, '(', ')')
        '[' -> readDelimitedBlock(input, index, '[', ']')
        else -> {
            val tokenStart = index
            if (input[index].isLetter() || input[index] == '_') {
                index += 1
                while (index < input.length && (input[index].isLetterOrDigit() || input[index] == '_')) {
                    index += 1
                }
            } else if (input[index].isDigit() || input[index] == '.' || input[index] == '-') {
                index += 1
                while (index < input.length && (input[index].isDigit() || input[index] == '.')) {
                    index += 1
                }
            } else {
                return null
            }
            BracedBlock(input.substring(tokenStart, index), index)
        }
    }
}

private fun parseSummationLowerBound(input: String): SummationLowerBound? {
    val separatorIndex = input.indexOf('=')
    if (separatorIndex <= 0 || separatorIndex >= input.lastIndex) {
        return null
    }
    val indexName = input.substring(0, separatorIndex).trim()
    val startExpression = input.substring(separatorIndex + 1).trim()
    if (!indexName.matches(Regex("^[A-Za-z_][A-Za-z0-9_]*$")) || startExpression.isBlank()) {
        return null
    }
    return SummationLowerBound(indexName, startExpression)
}

private fun evaluateConstantInteger(input: String, variableName: String): Int? {
    val normalized = normalizeMathExpression(input, variableName)
    val variableRegex = Regex("(?<![A-Za-z0-9_])${Regex.escape(variableName)}(?![A-Za-z0-9_])")
    if (variableRegex.containsMatchIn(normalized)) {
        return null
    }
    val expression = buildExpression(normalized, variableName) ?: return null
    val value = try {
        expression.evaluate()
    } catch (_: Throwable) {
        return null
    }
    if (!value.isFinite()) {
        return null
    }
    val rounded = kotlin.math.round(value).toInt()
    return rounded.takeIf { kotlin.math.abs(value - rounded) < 1e-6 }
}

private fun expandFiniteSum(
    indexName: String,
    startValue: Int,
    endValue: Int,
    body: String,
    variableName: String
): String? {
    if (endValue < startValue) {
        return "0"
    }
    val termCount = endValue - startValue + 1
    if (termCount > 512) {
        return null
    }
    val normalizedBody = normalizeMathExpression(body, variableName)
    val indexRegex = Regex("(?<![A-Za-z0-9_])${Regex.escape(indexName)}(?![A-Za-z0-9_])")
    val terms = (startValue..endValue).map { current ->
        val substituted = indexRegex.replace(normalizedBody, "($current)")
        "($substituted)"
    }
    return if (terms.isEmpty()) "0" else terms.joinToString("+")
}
