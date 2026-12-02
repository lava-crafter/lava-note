// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.pluginpoc

import com.lavacrafter.notes.data.math.*
import com.lavacrafter.plugin.math.MathResult
import com.lavacrafter.plugin.math.MathValue
import java.nio.file.Files
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MathCalculationTest {
    private fun result(input: String = "1/3+1/6") = MathResult(0, MathCalculation.hash(input), "test",
        MathResult.Status.EXACT, MathValue.rational("1", "2"), "0.5", 53, "real", emptyList(), "").toHost()

    @Test fun transportBecomesHostOwnedExactCacheWithoutChangingRawSource() {
        val input = "9007199254740993+1"
        val wire = MathResult(0, MathCalculation.hash(input), "test", MathResult.Status.EXACT,
            MathValue.integer("9007199254740994"), null, 0, "real", emptyList(), "")
        val doc = MathDocument.create(UUID.randomUUID().toString()).copy(expression = input, calculation = wire.toHost())
        assertEquals(doc, MathDocument.decode(doc.encode()))
        assertEquals("9007199254740994", doc.calculation!!.value!!.plainText())
        assertEquals(input, doc.expression)
        assertNull(MathDocument.decode(doc.copy(expression = "x+1").encode()).calculation)
    }

    @Test fun hostCacheRejectsCoercedMetadataAndInexactValuesClaimedAsExact() {
        val valid = result().json()
        for ((key, value) in listOf("revision" to "1", "revision" to 1.5, "precisionBits" to "53", "engine" to 42)) {
            assertThrows(IllegalArgumentException::class.java) { MathCalculation.read(JSONObject(valid.toString()).put(key, value)) }
        }
        assertThrows(IllegalArgumentException::class.java) { result().copy(value = MathValueNode(MathValueKind.DECIMAL, "0.5")) }
        assertThrows(IllegalArgumentException::class.java) { result().copy(approximation = "NaN") }
    }

    @Test fun derivedCacheCanArriveAfterDraftWithoutSequenceConflictAndReopensFromFormalSource() {
        val root = Files.createTempDirectory("math-exact-store-").toFile()
        try {
            val saved = PocDocumentStore(RuntimeEnvironment.getApplication(), root).use { store ->
                val doc = store.open("first").document.copy(expression = "1/3+1/6")
                store.draft(0, 1, doc)
                val computed = doc.copy(calculation = result())
                assertEquals(1L, store.save(0, UUID.randomUUID().toString(), 1, computed))
                assertFalse(store.snapshot().dirty)
                assertEquals(computed.calculation!!.copy(revision = 1), store.snapshot().document.calculation)
                computed.copy(calculation = computed.calculation.copy(revision = 1))
            }
            PocDocumentStore(RuntimeEnvironment.getApplication(), root).use { store ->
                assertEquals(saved, store.open("second").document)
                store.draft(1, 2, saved.copy(expression = "unknown(x)"))
                val newer = store.snapshot()
                assertTrue(newer.dirty)
                assertEquals("unknown(x)", newer.document.expression)
                assertNull(newer.document.calculation)
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun payloadTwoIsStillReadableWithoutExactCache() {
        val doc = MathDocument.create(UUID.randomUUID().toString())
        val envelope = com.lavacrafter.notes.data.plugins.DocumentEnvelope.decode(doc.encode())
        val payload = JSONObject(envelope.payload.toString(Charsets.UTF_8)).apply { put("version", 2); remove("calculation") }
        assertEquals(doc, MathDocument.decode(com.lavacrafter.notes.data.plugins.DocumentEnvelope(
            envelope.schema, envelope.documentId, payload.toString().toByteArray()).encode()))
    }
}
