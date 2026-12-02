// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.math.*
import com.lavacrafter.notes.math.compute.MathInputClient
import java.io.File
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MathInputClientDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val client = MathInputClient(context)

    @Test fun productionClientReturnsOrderedExactRawResultsWithoutPocActivityOrStorage() = runBlocking {
        val inputs = listOf("\\frac{1}{3}+\\frac{1}{6}", "\\sqrt{8}", "\\sin(\\pi/6)", "\\pi", "\\sqrt{2}", "9007199254740993+1")
        val results = client.evaluate(inputs, 17)
        assertTrue(results.all { it.status == MathCalculationStatus.EXACT && it.revision == 17L })
        assertEquals(MathValueNode(MathValueKind.RATIONAL, "1", "2"), results[0].value)
        assertEquals(MathValueNode(MathValueKind.RATIONAL, "1", "2"), results[2].value)
        assertEquals(MathValueNode(MathValueKind.SYMBOL, "Pi"), results[3].value)
        assertEquals(MathValueNode(MathValueKind.INTEGER, "9007199254740994"), results[5].value)
        results.forEachIndexed { index, result -> assertEquals(MathCalculation.hash(inputs[index]), result.inputHash) }
        val evidence = File(context.getExternalFilesDir(null), "plugin-p5c2").apply { mkdirs() }
        File(evidence, "raw-scalar-results.json").writeText(JSONObject().put("api", android.os.Build.VERSION.SDK_INT)
            .put("pocActivityUsed", false).put("productionConsumersSwitched", false)
            .put("inputs", JSONArray(inputs)).put("results", JSONArray().also { a -> results.forEach { a.put(it.json()) } }).toString(2))
        assertNoOutputs()
    }

    @Test fun badFieldAndDecimalStatusDoNotDiscardValidCoordinateNeighbour() = runBlocking {
        val results = client.evaluate(listOf("unknown(2)", "\\frac{1}{3}", "16777217.125", "\\sum_{i=1}^{3}{i^2}"), 9)
        assertEquals(MathCalculationStatus.UNSUPPORTED, results[0].status)
        assertEquals(MathValueNode(MathValueKind.RATIONAL, "1", "3"), results[1].value)
        assertEquals(MathCalculationStatus.APPROXIMATE, results[2].status)
        assertEquals(16777217.125, results[2].approximation!!.toDouble(), 0.0)
        assertEquals(results[3].json().toString(), MathValueNode(MathValueKind.INTEGER, "14"), results[3].value)
        assertNoOutputs()
    }

    @Test fun zeroBudgetAndCanceledCallsReleaseBindingsSessionsAndFiles() = runBlocking {
        assertTrue(client.evaluate(listOf("1/2", "3"), 0, 0).all { it.status == MathCalculationStatus.TIMEOUT })
        val before = File("/proc/self/fd").list()!!.size
        repeat(8) {
            val request = launch { client.evaluate(List(16) { "\\sqrt{8}" }, it.toLong()) }
            yield()
            request.cancelAndJoin()
        }
        assertEquals(MathValueNode(MathValueKind.RATIONAL, "1", "2"), client.evaluate(listOf("1/2"), 3).single().value)
        assertNoOutputs()
        assertTrue("Host FD growth", File("/proc/self/fd").list()!!.size <= before + 8)
    }

    @Test fun concurrentCallersKeepInputsAndRevisionsIsolated() = runBlocking {
        val first = async { client.evaluate(listOf("1/2"), 31) }
        val second = async { client.evaluate(listOf("9007199254740993+1"), 32) }
        assertEquals(31, first.await().single().revision.toInt())
        assertEquals(32, second.await().single().revision.toInt())
        assertEquals("9007199254740994", second.await().single().value!!.text)
        assertNoOutputs()
    }

    @Test fun scalarGroupingRealRootsAndDecimalProvenanceWorkOnApi24() = runBlocking {
        val results = client.evaluate(listOf("\\frac{2}{3}^2", "2\\sum_{i=1}^{2}{i}", "\\sqrt[3]{-8}",
            "\\sum_{i=1.0}^{3}{i}", "\\sqrt[3.0]{-8}", "2^0.5", "\\log_{2}{8}", "asin(1)", "ceil(3/2)", "min(2,3)",
            "(".repeat(33) + "1" + ")".repeat(33), "2^(1+1)", "2^sqrt(2)", "2^(2^500)"), 44)
        assertEquals(results[0].json().toString(), MathValueNode(MathValueKind.RATIONAL, "4", "9"), results[0].value)
        assertEquals(results[1].json().toString(), MathValueNode(MathValueKind.INTEGER, "6"), results[1].value)
        assertEquals(results[2].json().toString(), MathValueNode(MathValueKind.INTEGER, "-2"), results[2].value)
        results.subList(3, 6).forEach { assertEquals(it.message, MathCalculationStatus.APPROXIMATE, it.status) }
        assertEquals(6.0, results[3].approximation!!.toDouble(), 0.0)
        assertEquals(-2.0, results[4].approximation!!.toDouble(), 0.0)
        assertEquals(MathValueNode(MathValueKind.INTEGER, "3"), results[6].value)
        assertEquals(MathCalculationStatus.EXACT, results[7].status)
        assertEquals(MathValueNode(MathValueKind.INTEGER, "2"), results[8].value)
        assertEquals(MathValueNode(MathValueKind.INTEGER, "2"), results[9].value)
        assertEquals(MathCalculationStatus.UNSUPPORTED, results[10].status)
        assertEquals(MathValueNode(MathValueKind.INTEGER, "4"), results[11].value)
        assertEquals(MathCalculationStatus.EXACT, results[12].status)
        assertEquals(Math.pow(2.0, kotlin.math.sqrt(2.0)), results[12].approximation!!.toDouble(), 1e-14)
        assertEquals(MathCalculationStatus.UNSUPPORTED, results[13].status)
        assertNoOutputs()
    }

    private fun assertNoOutputs() {
        assertTrue(File(context.cacheDir, "math-compute").listFiles().orEmpty().none { it.name.endsWith(".pending") })
    }
}
