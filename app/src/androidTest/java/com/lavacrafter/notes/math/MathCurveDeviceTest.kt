// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.math.compute.MathCurveQuery
import com.lavacrafter.notes.math.compute.MathFunctionStatus
import com.lavacrafter.notes.math.compute.MathInputClient
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * P7-B3: parametric, polar and implicit curves through the production client (math2/7, Binder), at the
 * phone's full width (1440px over the view). Times go to files/e2e/math-p7-curves/timings.json.
 */
@RunWith(AndroidJUnit4::class)
class MathCurveDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val client = MathInputClient(context)
    private fun query(input: String, half: Double = 3.0, t0: Double = 0.0, t1: Double = 2 * Math.PI) =
        MathCurveQuery(input, -half, half, -half, half, 2 * half / 1440, 2 * half / 1440, t0, t1)

    @Test fun eachKindIsRecognizedAndDrawnOnItsCurve() = runBlocking<Unit> {
        val timings = JSONObject()
        suspend fun curve(q: MathCurveQuery) = run {
            val started = System.nanoTime()
            client.evaluateCurve(q).also { timings.put(q.input, (System.nanoTime() - started) / 1e6) }
        }
        val circle = curve(query("(\\cos(t), \\sin(t))"))
        assertEquals(MathFunctionStatus.READY, circle.status)
        assertEquals(MathCurveKind.PARAMETRIC, circle.kind)
        assertTrue(circle.points.all { abs(hypot(it.x, it.y) - 1) < 1e-9 })
        assertTrue(circle.points.drop(1).all { it.connected })

        val rose = curve(query("r=2\\cos(3\\theta)", t1 = Math.PI))
        assertEquals(MathCurveKind.POLAR, rose.kind)
        assertTrue(rose.points.size > 100)

        // Folium x³ + y³ = 3xy: every point is on it (residual over gradient, in pixels).
        val folium = curve(query("x^3+y^3=3xy"))
        assertEquals(MathFunctionStatus.READY, folium.status)
        assertEquals(MathCurveKind.IMPLICIT, folium.kind)
        val px = 6.0 / 1440
        assertTrue(folium.points.all { p ->
            val f = p.x * p.x * p.x + p.y * p.y * p.y - 3 * p.x * p.y
            abs(f) / maxOf(1e-9, hypot(3 * p.x * p.x - 3 * p.y, 3 * p.y * p.y - 3 * p.x)) < 0.5 * px
        })

        // A pole and a jump are not joined across.
        val hyperbola = curve(query("xy=1"))
        assertTrue(hyperbola.points.zipWithNext().none { (a, b) -> b.connected && a.x * b.x < 0 })
        val tan = curve(query("(\\tan(t), t)", t0 = -3.0, t1 = 3.0))
        // tan t leaves the view towards +∞ and returns from −∞: no line between the two sides.
        assertTrue(tan.points.zipWithNext().none { (a, b) -> b.connected && a.x * b.x < 0 && minOf(abs(a.x), abs(b.x)) > 3 })

        assertEquals(MathFunctionStatus.UNSUPPORTED, client.evaluateCurve(query("x^2+z^2=1")).status)
        File(context.getExternalFilesDir(null), "e2e/math-p7-curves").apply { mkdirs() }.resolve("timings.json").writeText(timings.toString(2))
    }
}
