// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.pluginpoc

import com.lavacrafter.plugin.math.CurveBatch
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PocCurvePipelineTest {
    private fun key(expression: String = "x", revision: Long = 0, width: Int = 500, engine: String = "test") =
        PocCurveKey.create(revision, expression, engine, -1.0, 1.0, -1.0, 1.0, width)
    private fun batch(key: PocCurveKey) = CurveBatch(key.revision, key.inputHash, key.engine,
        key.minX, key.maxX, key.minY, key.maxY, 12,
        List(key.count) { index -> CurveBatch.Point(-1.0 + 2.0 * index / (key.count - 1),
            if (index == 1) Double.NaN else .125, index > 2) })

    @Test fun batchRoundTripsMetadataDoubleAndBreaks() {
        val original = batch(key())
        val bytes = ByteArrayOutputStream().also(original::write).toByteArray()
        val restored = CurveBatch.read(ByteArrayInputStream(bytes))
        assertTrue(key().matches(restored))
        assertEquals(.125, restored.points[0].y, 0.0)
        assertTrue(restored.points[1].y.isNaN())
        assertFalse(restored.points[2].connected)
        assertEquals(12L, restored.computeNanos)
        assertThrows(UnsupportedOperationException::class.java) { (restored.points as MutableList<CurveBatch.Point>).clear() }
    }

    @Test fun resultReadRejectsVersionTrailingBytesAndByteBudget() {
        val bytes = ByteArrayOutputStream().also(batch(key())::write).toByteArray()
        assertThrows(java.io.IOException::class.java) { CurveBatch.read(ByteArrayInputStream(bytes + 1.toByte())) }
        bytes[3] = 99
        assertThrows(java.io.IOException::class.java) { CurveBatch.read(ByteArrayInputStream(bytes)) }
        val input = ByteArrayInputStream(ByteArray(CurveBatch.MAX_BYTES * 2))
        assertThrows(java.io.IOException::class.java) { CurveBatch.read(input) }
        assertEquals(CurveBatch.MAX_BYTES - 1, input.available())
    }

    @Test fun invalidCoordinatesConnectionsAndViewportAreRejected() {
        val k = key()
        assertThrows(IllegalArgumentException::class.java) {
            CurveBatch(0, k.inputHash, "test", -1.0, 1.0, -1.0, 1.0, 0,
                listOf(CurveBatch.Point(-1.0, Double.NaN, false), CurveBatch.Point(1.0, 0.0, true)))
        }
        assertThrows(IllegalArgumentException::class.java) { CurveBatch.validateViewport(0.0, Double.POSITIVE_INFINITY, -1.0, 1.0) }
    }

    @Test fun bucketReuseDoesNotMixRevisionsEnginesOrPrecision() {
        assertEquals(key(width = 500), key(width = 510))
        assertNotEquals(key(width = 500), key(width = 800))
        assertNotEquals(key(), key(revision = 1))
        assertNotEquals(key(), key(engine = "new-engine"))
        assertNotEquals(key(), key(expression = "x+1"))
    }

    @Test fun oldSessionGenerationRevisionAndMetadataCannotPublishOutOfOrder() {
        val gate = PocCurvePublication()
        val old = PocCurveTicket("session", 1, key())
        val latest = PocCurveTicket("session", 2, key("x+1"))
        gate.select(old)
        assertTrue(gate.accepts(old, batch(old.key), 0))
        gate.select(latest)
        assertFalse(gate.accepts(old, batch(old.key), 0))
        assertFalse(gate.accepts(latest, batch(old.key), 0))
        assertFalse(gate.accepts(latest, batch(latest.key), 1))
        assertTrue(gate.accepts(latest, batch(latest.key), 0))
        gate.select(latest.copy(sessionId = "reconnected"))
        assertFalse(gate.accepts(latest, batch(latest.key), 0))
        gate.select(null)
        assertFalse(gate.accepts(latest, batch(latest.key), 0))
    }

    @Test fun cacheEvictsLeastRecentlyUsedAndRespectsByteLimit() {
        val cache = PocCurveCache(maxEntries = 2)
        val a = PocCurveResult(key("a"), batch(key("a")))
        val b = PocCurveResult(key("b"), batch(key("b")))
        val c = PocCurveResult(key("c"), batch(key("c")))
        cache.put(a); cache.put(b); assertSame(a, cache[a.key]); cache.put(c)
        assertNull(cache[b.key]); assertEquals(2, cache.size)
        val bytes = PocCurveCache(maxBytes = a.estimatedBytes)
        bytes.put(a); bytes.put(b)
        assertEquals(1, bytes.size)
        assertTrue(bytes.bytes <= a.estimatedBytes)
        assertNull(bytes[a.key])
    }

    @Test fun exportRejectsMissingStaleAndWrongInputResults() {
        assertThrows(IllegalArgumentException::class.java) { PocRenderScene.requireExportable(PocHostState()) }
        val k = key("sin(x)")
        val result = com.lavacrafter.notes.data.math.MathCalculation(0, k.inputHash, "test",
            com.lavacrafter.notes.data.math.MathCalculationStatus.UNEVALUATED,
            com.lavacrafter.notes.data.math.MathValueNode(com.lavacrafter.notes.data.math.MathValueKind.SYMBOL, "x"))
        val state = PocHostState(ready = true, stale = false, exactStale = false, engine = "test", curve = PocCurveResult(k, batch(k)),
            document = com.lavacrafter.notes.data.math.MathDocument.create(PocDocumentStore.DOCUMENT_ID).copy(calculation = result))
        PocRenderScene.requireExportable(state)
        assertThrows(IllegalStateException::class.java) { PocRenderScene.requireExportable(state.copy(stale = true)) }
        assertThrows(IllegalStateException::class.java) { PocRenderScene.requireExportable(state.copy(revision = 1)) }
    }
}
