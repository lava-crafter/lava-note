// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.math

import com.lavacrafter.notes.data.plugins.DocumentEnvelope
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

data class MathDocument(
    val id: String,
    val expressionId: String,
    val pointId: String,
    val expression: String = "sin(x)",
    val pointX: Double = 1.0,
    val pointY: Double = 1.0,
    val narrow: Boolean = false,
    val graphVisible: Boolean = true,
    val calculation: MathCalculation? = null,
) {
    init {
        listOf(id, expressionId, pointId).forEach(DocumentEnvelope::requireUuid)
        require(expressionId != pointId)
        require(expression.length <= 128 && pointX.isFinite() && pointY.isFinite())
        require(kotlin.math.abs(pointX) <= 1e6 && kotlin.math.abs(pointY) <= 1e6)
    }
    fun encode(): ByteArray {
        val objects = JSONArray()
            .put(JSONObject().put("id", expressionId).put("type", "expression").put("input", expression).put("domain", "real"))
            .put(JSONObject().put("id", pointId).put("type", "point").put("x", pointX).put("y", pointY).put("approximate", true))
        val payload = JSONObject().put("format", "LMATH").put("version", 3).put("objects", objects)
            .put("editor", JSONObject().put("narrow", narrow).put("graphVisible", graphVisible))
            .put("calculation", calculation?.takeIf { it.inputHash == MathCalculation.hash(expression) }?.json() ?: JSONObject.NULL)
        return DocumentEnvelope(SCHEMA, id, payload.toString().toByteArray(Charsets.UTF_8)).encode()
    }
    companion object {
        const val SCHEMA = "lava.math/1"
        fun create(id: String) = MathDocument(id, UUID.nameUUIDFromBytes("$id/expression".toByteArray()).toString(), UUID.nameUUIDFromBytes("$id/point".toByteArray()).toString())
        fun decode(bytes: ByteArray): MathDocument {
            val envelope = DocumentEnvelope.decode(bytes)
            require(envelope.schema == SCHEMA)
            val root = JSONObject(envelope.payload.toString(Charsets.UTF_8))
            val version = root.get("version")
            require(root.get("format") == "LMATH" && (version == 1 || version == 2 || version == 3))
            require(root.keys().asSequence().toSet() == if (version == 1) setOf("format", "version", "objects")
                else if (version == 2) setOf("format", "version", "objects", "editor")
                else setOf("format", "version", "objects", "editor", "calculation"))
            val editor = if (version != 1) root.getJSONObject("editor") else null
            if (editor != null) {
                require(editor.keys().asSequence().toSet() == setOf("narrow", "graphVisible"))
                require(editor.get("narrow") is Boolean && editor.get("graphVisible") is Boolean)
            }
            val objects = root.getJSONArray("objects")
            require(objects.length() == 2) { "Unsupported host math document" }
            val expression = objects.getJSONObject(0)
            val point = objects.getJSONObject(1)
            require(expression.keys().asSequence().toSet() == setOf("id", "type", "input", "domain"))
            require(point.keys().asSequence().toSet() == setOf("id", "type", "x", "y", "approximate"))
            require(expression.get("type") == "expression" && expression.get("domain") == "real")
            require(point.get("type") == "point" && point.get("approximate") == true)
            require(expression.get("input") is String && point.get("x") is Number && point.get("y") is Number)
            return MathDocument(envelope.documentId, expression.getString("id"), point.getString("id"),
                expression.getString("input"), point.getDouble("x"), point.getDouble("y"),
                editor?.getBoolean("narrow") ?: false, editor?.getBoolean("graphVisible") ?: true,
                if (version == 3 && !root.isNull("calculation")) MathCalculation.read(root.getJSONObject("calculation")) else null)
        }
        fun recoverOldDraft(bytes: ByteArray, base: MathDocument): MathDocument {
            val draft = JSONObject(bytes.toString(Charsets.UTF_8))
            require(draft.keys().asSequence().toSet() == setOf("schema", "expression", "pointX", "pointY"))
            require(draft.get("schema") == "math-editor/1" && draft.get("expression") is String)
            require(draft.get("pointX") is Number && draft.get("pointY") is Number)
            return base.copy(expression = draft.getString("expression"), pointX = draft.getDouble("pointX"), pointY = draft.getDouble("pointY"))
        }
    }
}
