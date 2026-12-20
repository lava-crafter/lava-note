// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalSerializationApi::class)

package com.lavacrafter.notes.sync.wire

import java.io.File
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.schema.ProtoBufSchemaGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * docs/sync-protocol.proto must describe exactly what the message classes encode. The library's
 * schema generator writes proto2 with explicit `optional`; proto3 implicit presence is the same on
 * the wire for the field types used here (no repeated scalars, whose packing would differ), so
 * both files are reduced to their declarations and compared.
 */
class WireSchemaTest {

    @Test
    fun publishedSchemaMatchesTheMessageClasses() {
        val generated = ProtoBufSchemaGenerator.generateSchemaText(
            listOf(WireFrame.serializer().descriptor),
            "lavanote.sync.v1",
        )
        val path = System.getProperty("lava.sync.wireSchema") ?: error("lava.sync.wireSchema is not set")
        val published = File(path).readText()
        assertEquals(
            "docs/sync-protocol.proto does not match the message classes. Generated:\n$generated",
            declarations(generated),
            declarations(published),
        )
    }

    @Test
    fun reducerSeesEveryMessage() {
        val path = System.getProperty("lava.sync.wireSchema") ?: error("lava.sync.wireSchema is not set")
        val declared = declarations(File(path).readText())
        assertTrue(declared.contains("message Frame oneof body: Hello hello = 1"))
        assertTrue(declared.contains("enum CloseCode: WRONG_PEER = 3"))
        assertTrue(declared.contains("message Record: repeated Counter version = 3"))
    }

    /** Sorted "container: [label] type name = number" lines; comments, `optional` and layout dropped. */
    private fun declarations(schema: String): Set<String> {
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
                    val words = statement.filter { it != "optional" }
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
}
