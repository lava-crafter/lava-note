// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync

/** Sorted "container: [label] type name = number" lines; comments, `optional`, `required` and layout dropped. */
internal fun schemaDeclarations(schema: String): Set<String> {
    val result = sortedSetOf<String>()
    val scopes = ArrayDeque<String>()
    val text = schema.lines().joinToString("\n") { it.substringBefore("//") }
    val tokens = Regex("""[{};]|[^\s{};]+(?:\s*=\s*\S+?(?=;))?|[^\s{};]+""").findAll(text).map { it.value }
    val statement = mutableListOf<String>()
    for (token in tokens) {
        when (token) {
            "{" -> {
                scopes.addLast(statement.joinToString(" "))
                statement.clear()
            }
            "}" -> {
                scopes.removeLast()
                statement.clear()
            }
            ";" -> {
                val words = statement.filter { it != "optional" && it != "required" }
                if (scopes.isNotEmpty() && words.isNotEmpty()) {
                    val line = words.joinToString(" ").replace(Regex("""\s*=\s*"""), " = ")
                    result += "${scopes.joinToString(" ")}: $line"
                }
                statement.clear()
            }
            else -> statement += token
        }
    }
    return result
}
