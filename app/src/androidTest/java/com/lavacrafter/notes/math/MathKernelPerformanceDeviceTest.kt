// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lavacrafter.notes.MainActivity
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.math.compute.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * P6-4: measures the installed plugin through the production client, so the same test can run against
 * a pre-P6 baseline build and the current one on the same phone. Writes files/e2e/math-kernel-perf/<engine>.json.
 * Times are host wall-clock round trips (bind, compute, decode); medians of [REPS] after one warm-up.
 * The host's activity stays in front throughout: with only the instrumentation process as its client the
 * plugin counts as background, and the system's background app freezer froze it mid-request.
 */
@RunWith(AndroidJUnit4::class)
class MathKernelPerformanceDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val client = MathInputClient(context)

    private companion object {
        const val REPS = 7
        /** The P6-1 probe corpus. */
        val SCALARS = listOf("sqrt(-1)", "log(-1)", "log(0)", "1/0", "0^0", "\\sqrt{-4}", "(-8)^(1/3)", "sin(pi/5)",
            "cos(pi/12)", "tan(pi/8)", "sin(pi/7)", "log(8)/log(2)", "\\log_{2}{8}", "\\log_{3}{5}", "e^2", "asin(1/2)",
            "acos(-1)", "atan(1)", "sqrt(2)+sqrt(8)", "sqrt(3+2*sqrt(2))", "1/sqrt(2)", "\\frac{1}{1+\\sqrt{2}}", "abs(-3/4)",
            "floor(pi)", "2^100", "sinh(0)", "cos(1)", "pi^2/6", "sqrt(12)/sqrt(3)", "(x^2-1)/(x-1)", "x+1", "sin(x)^2+cos(x)^2")
        val FUNCTIONS = listOf("y=x^2", "y=\\sin(x)", "y=\\frac{1}{x-1}", "y=\\sqrt{x}", "y=\\frac{x^2-1}{x-1}-6",
            "y=e^{x}", "y=x^3-3x", "y=\\frac{x+2}{x^2-4}")
        val PLUGIN = MathComputeConfig.PLUGIN_PACKAGE
    }

    private fun millis(nanos: Long) = nanos / 1e6
    private fun stats(samples: List<Long>): JSONObject {
        val sorted = samples.sorted()
        return JSONObject().put("medianMs", millis(sorted[sorted.size / 2])).put("minMs", millis(sorted.first()))
            .put("maxMs", millis(sorted.last())).put("n", sorted.size)
    }
    private suspend fun timed(block: suspend () -> Unit): Long { val t = System.nanoTime(); block(); return System.nanoTime() - t }
    private suspend fun repeated(block: suspend () -> Unit): JSONObject { block(); return stats(List(REPS) { timed(block) }) }

    private fun shell(command: String): String {
        val fd = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { it.readText() }
    }
    private fun pluginMemory(): JSONObject {
        val text = shell("dumpsys meminfo $PLUGIN")
        fun kb(pattern: String) = Regex(pattern, RegexOption.MULTILINE).find(text)?.groupValues?.get(1)?.toLong()
        return JSONObject().put("totalPssKb", kb("TOTAL PSS:\\s+(\\d+)") ?: kb("^\\s*TOTAL\\s+(\\d+)"))
            .put("javaHeapKb", kb("Java Heap:\\s+(\\d+)")).put("nativeHeapKb", kb("Native Heap:\\s+(\\d+)"))
            .put("codeKb", kb("Code:\\s+(\\d+)")).put("running", "MEMINFO in pid" in text)
    }
    private fun hostGc() = (Debug.getRuntimeStat("art.gc.gc-count") ?: "0").toLong() to (Debug.getRuntimeStat("art.gc.gc-time") ?: "0").toLong()
    private fun forceStopPlugin() { shell("am force-stop --user 0 $PLUGIN"); SystemClock.sleep(500) }

    private fun demands(sampleCount: Int) = FUNCTIONS.mapIndexed { i, input ->
        val expression = input.removePrefix("y=")
        MathFunctionDemand(MathFunctionGeometryKey(1, 0, 0, 0, 0, emptyList(), 0, "perf", "f$i", expression, input, "x",
            GraphOrientation.Y_OF_X, null, null, 0, 0, 0, 0, 0, 0), MathGraphQuery(input, "x", sampleCount = sampleCount))
    }

    @Test fun measureInstalledPlugin() {
        ActivityScenario.launch(MainActivity::class.java).use {
            SystemClock.sleep(3000)
            runBlocking { measure() }
        }
    }

    /** Cold start alone, with enough samples to tell Core's extra initialization from noise. */
    @Test fun measureColdStart() {
        ActivityScenario.launch(MainActivity::class.java).use {
            SystemClock.sleep(3000)
            runBlocking {
                val scalar = List(10) { forceStopPlugin(); timed { client.evaluate(listOf("\\frac{1}{3}+\\frac{1}{6}"), 1) } }
                val graph = List(10) { forceStopPlugin(); timed { client.evaluateGraph(MathGraphQuery("y=x^2", sampleCount = 801)) } }
                val engine = client.evaluateGraph(MathGraphQuery("y=x^2", sampleCount = 81)).engine
                val dir = File(context.getExternalFilesDir(null), "e2e/math-kernel-perf").apply { mkdirs() }
                File(dir, "cold-" + engine.replace(Regex("[^A-Za-z0-9.-]+"), "_") + ".json").writeText(JSONObject()
                    .put("engine", engine).put("coldFirstScalar", stats(scalar)).put("coldFirstGraph", stats(graph))
                    .put("scalarSamplesMs", JSONArray(scalar.map(::millis))).put("graphSamplesMs", JSONArray(graph.map(::millis))).toString(2))
            }
        }
    }

    private suspend fun measure() {
        val out = JSONObject().put("device", android.os.Build.MODEL).put("api", android.os.Build.VERSION.SDK_INT).put("reps", REPS)

        // Cold: a stopped plugin process starts, initializes Core and answers one request.
        val coldScalar = List(3) { forceStopPlugin(); timed { client.evaluate(listOf("\\frac{1}{3}+\\frac{1}{6}"), 1) } }
        val coldGraph = List(3) { forceStopPlugin(); timed { client.evaluateGraph(MathGraphQuery("y=x^2", sampleCount = 801)) } }
        out.put("coldFirstScalar", stats(coldScalar)).put("coldFirstGraph", stats(coldGraph))
        val engine = client.evaluateGraph(MathGraphQuery("y=x^2", sampleCount = 81)).engine
        out.put("engine", engine).put("pluginAfterInit", pluginMemory())
        val (gcCount0, gcTime0) = hostGc(); val pss0 = Debug.getPss()

        // Exact lane: each corpus input alone, and the corpus as two 16-input batches.
        val perInput = JSONObject()
        val statuses = JSONObject()
        for ((i, input) in SCALARS.withIndex()) {
            perInput.put(input, repeated { client.evaluate(listOf(input), i.toLong()) })
            statuses.put(input, client.evaluate(listOf(input), 0).single().status.name)
        }
        val medians = SCALARS.map { perInput.getJSONObject(it).getDouble("medianMs") }
        out.put("scalarPerInput", perInput).put("scalarStatuses", statuses)
            .put("scalarPerInputMedianSumMs", medians.sum())
            .put("scalarBatch32", repeated { SCALARS.chunked(16).forEach { client.evaluate(it, 2) } })

        // Graph lane: sampling throughput at a page's size and at the protocol maximum.
        val graph = JSONObject()
        for (count in listOf(801, 16384)) {
            val perFunction = JSONObject()
            // A sample past the plugin's 2000ms budget comes back TIMEOUT: counted, not a failure.
            val statusCounts = mutableMapOf<String, Int>()
            for (input in FUNCTIONS) perFunction.put(input, repeated {
                val status = client.evaluateGraph(MathGraphQuery(input, sampleCount = count)).status.name
                statusCounts[status] = (statusCounts[status] ?: 0) + 1
            })
            val total = FUNCTIONS.sumOf { perFunction.getJSONObject(it).getDouble("medianMs") }
            graph.put("$count", JSONObject().put("perFunction", perFunction).put("medianSumMs", total)
                .put("pointsPerMs", count * FUNCTIONS.size / total).put("statuses", JSONObject(statusCounts.toMap())))
        }
        out.put("graph", graph)

        // math2/6 analysis, when the installed plugin has it.
        val analysis = JSONObject()
        val available = runCatching { client.analyzeGraph(FUNCTIONS.first(), "x") }.isSuccess
        analysis.put("available", available)
        if (available) for (input in FUNCTIONS) analysis.put(input, repeated { client.analyzeGraph(input, "x") })
        else analysis.put("failure", repeated { runCatching { client.analyzeGraph(FUNCTIONS.first(), "x") } })
        out.put("analyzeGraph", analysis)

        // A page of eight functions through the production preparer: without analysis, with a cold
        // analysis cache (what a first draw waits for), and with a warm one.
        val evaluate: suspend (MathGraphQuery) -> MathFunctionResult = { client.evaluateGraph(it) }
        val page = demands(801)
        val none = MathFunctionPreparer(evaluate = evaluate)
        val cold = repeated {
            val cache = MathFunctionAnalysisCache { input, variable -> client.analyzeGraph(input, variable) }
            MathFunctionPreparer(cache::get, evaluate = evaluate).prepareDemands(page)
        }
        val warmCache = MathFunctionAnalysisCache { input, variable -> client.analyzeGraph(input, variable) }
        val warmPreparer = MathFunctionPreparer(warmCache::get, evaluate = evaluate)
        out.put("pagePrepare8", JSONObject().put("noAnalysis", repeated { none.prepareDemands(page) })
            .put("coldAnalysis", cold).put("warmAnalysis", repeated { warmPreparer.prepareDemands(page) })
            .put("analysesAvailable", page.count { warmCache.get(it.query!!.input, "x") != null }))

        val (gcCount1, gcTime1) = hostGc()
        out.put("pluginAfterWorkload", pluginMemory())
            .put("host", JSONObject().put("pssBeforeKb", pss0).put("pssAfterKb", Debug.getPss())
                .put("gcCount", gcCount1 - gcCount0).put("gcTimeMs", gcTime1 - gcTime0))

        val dir = File(context.getExternalFilesDir(null), "e2e/math-kernel-perf").apply { mkdirs() }
        File(dir, engine.replace(Regex("[^A-Za-z0-9.-]+"), "_") + ".json").writeText(out.toString(2))
        assertTrue(engine.isNotEmpty())
    }
}
