// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.pluginpoc

import com.lavacrafter.notes.data.plugins.DocumentEnvelope
import com.lavacrafter.notes.data.math.MathDocument
import java.io.ByteArrayInputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PocDocumentProtocolTest {
    @Test fun documentRoundTripPreservesInputAndDoubleCoordinates() {
        val value = MathDocument.create(java.util.UUID.randomUUID().toString()).copy(expression = "x*x-2", pointX = 16_777.125, pointY = 1.0 / 3.0)
        val restored = MathDocument.decode(value.encode())
        assertEquals(value.expression, restored.expression)
        assertEquals(value.pointX, restored.pointX, 0.0)
        assertEquals(value.pointY, restored.pointY, 0.0)
    }

    @Test fun unsupportedSchemaAndNonFiniteCoordinatesAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { MathDocument.create(java.util.UUID.randomUUID().toString()).copy(pointX = Double.NaN) }
        assertThrows(java.io.IOException::class.java) {
            MathDocument.decode("""{"schema":"math-editor/9","expression":"x","pointX":0,"pointY":0}""".toByteArray())
        }
    }

    @Test fun fdReadStopsAtTheDocumentBudget() {
        val input = ByteArrayInputStream(ByteArray(DocumentEnvelope.MAX_BYTES * 4))
        assertThrows(java.io.IOException::class.java) { DocumentEnvelope.readBytes(input) }
        assertEquals(DocumentEnvelope.MAX_BYTES * 3 - 1, input.available())
    }

    @Test fun hostIdsLayoutAndRawInputSurviveSaveWithoutPlugin() {
        val original = MathDocument.create(java.util.UUID.randomUUID().toString()).copy(
            expression = "1/3 + unknown(x)", narrow = true, graphVisible = false)
        val restored = MathDocument.decode(original.encode())
        assertEquals(original, restored)
        assertEquals(original.expressionId, restored.copy(expression = "x+1").expressionId)
        assertEquals(original.pointId, MathDocument.create(original.id).pointId)
    }

    @Test fun oldCheckpointSourceAndDraftAreReadByHostWithStableIds() {
        val original = MathDocument.create(java.util.UUID.randomUUID().toString())
        val envelope = DocumentEnvelope.decode(original.encode())
        val payload = org.json.JSONObject(envelope.payload.toString(Charsets.UTF_8))
        payload.remove("calculation"); payload.remove("editor"); payload.put("version", 1)
        val old = DocumentEnvelope(envelope.schema, envelope.documentId, payload.toString().toByteArray()).encode()
        assertEquals(original, MathDocument.decode(old))
        val draft = """{"schema":"math-editor/1","expression":"sqrt(2)","pointX":2,"pointY":3}""".toByteArray()
        val recovered = MathDocument.recoverOldDraft(draft, MathDocument.decode(old))
        assertEquals(original.expressionId, recovered.expressionId)
        assertEquals("sqrt(2)", recovered.expression)
    }

    @Test fun unknownContentAndWrongTypesCannotBeSilentlyLost() {
        val doc = MathDocument.create(java.util.UUID.randomUUID().toString())
        val envelope = DocumentEnvelope.decode(doc.encode())
        for (change in listOf<(org.json.JSONObject) -> Unit>(
            { it.put("version", 4) }, { it.put("version", 2.5) }, { it.put("future", true) },
            { it.getJSONArray("objects").getJSONObject(0).put("domain", "complex") },
            { it.getJSONArray("objects").getJSONObject(1).put("approximate", "true") },
            { it.getJSONObject("editor").put("narrow", "true") },
        )) {
            val payload = org.json.JSONObject(envelope.payload.toString(Charsets.UTF_8)).also(change)
            val bytes = DocumentEnvelope(envelope.schema, envelope.documentId, payload.toString().toByteArray()).encode()
            assertThrows(IllegalArgumentException::class.java) { MathDocument.decode(bytes) }
        }
    }

}
