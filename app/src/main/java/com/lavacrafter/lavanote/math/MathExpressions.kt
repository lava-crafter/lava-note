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
import net.objecthunter.exp4j.function.Function

data class ParsedGraphInput(
    val expression: String,
    val variableName: String,
    val orientation: GraphOrientation
)

private val knownFunctions = setOf(
    "sin",
    "cos",
    "tan",
    "cot",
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

fun evaluateExpression(expression: Expression, variableName: String, value: Float): Float? {
    return try {
        expression.setVariable(variableName, value.toDouble())
        expression.evaluate().toFloat()
    } catch (_: Throwable) {
        null
    }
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
        builder.append(token)
    }
    return builder.toString()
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
        token.matches(Regex("^[0-9.]+$")) -> TokenType.NUMBER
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
        val argumentStart = sqrtIndex + 5
        val argument = readBracedBlock(result, argumentStart) ?: return result
        val replacement = "sqrt(${argument.content})"
        result = result.substring(0, sqrtIndex) + replacement + result.substring(argument.nextIndex)
    }
}

private data class BracedBlock(
    val content: String,
    val nextIndex: Int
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
