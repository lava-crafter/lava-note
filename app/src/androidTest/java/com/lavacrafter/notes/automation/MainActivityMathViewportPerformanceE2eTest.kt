// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.GraphOrientation
import com.lavacrafter.notes.math.MathOverlayView
import com.lavacrafter.notes.math.ParsedGraphInput
import com.lavacrafter.notes.math.createMathFunctionWidget
import com.lavacrafter.notes.math.normalizeMathWorkspaceWidget
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pans and pinches on a math page with several (and complicated) functions, measured with real frames:
 * no Compose test rule, whose test clock recomposes only when the test idles. Two-finger gestures zoom
 * and pan even when the first finger lands on a curve; geometry keeps up (no faded curves during a
 * gesture, current again soon after); a function whose equation label is wider than the screen draws
 * (it used to throw while drawing). Results go to files/e2e/math-viewport-performance/perf.json.
 */
class MainActivityMathViewportPerformanceE2eTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val main = Handler(Looper.getMainLooper())
    private var overlay: MathOverlayView? = null

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null; val latch = CountDownLatch(1)
        main.post { try { result = block() } finally { latch.countDown() } }
        check(latch.await(10, TimeUnit.SECONDS)) { "main thread busy" }
        @Suppress("UNCHECKED_CAST") return result as T
    }
    private fun shell(command: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText() }
    private fun views(view: View): List<MathOverlayView> = when (view) {
        is MathOverlayView -> listOf(view); is ViewGroup -> (0 until view.childCount).flatMap { views(view.getChildAt(it)) }; else -> emptyList()
    }
    private fun inject(action: Int, points: List<Offset>, down: Long) {
        val properties = Array(points.size) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = points.map { p -> MotionEvent.PointerCoords().apply { x = p.x; y = p.y; pressure = 1f; size = 1f } }.toTypedArray()
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, points.size, properties, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        try { instrumentation.uiAutomation.injectInputEvent(event, true) } finally { event.recycle() }
    }
    private fun gesture(a0: Offset, a1: Offset, b0: Offset, b1: Offset, steps: Int, stepMillis: Long = 8) {
        val down = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, listOf(a0), down)
        inject(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), listOf(a0, b0), down)
        for (s in 1..steps) { SystemClock.sleep(stepMillis); val t = s / steps.toFloat(); inject(MotionEvent.ACTION_MOVE, listOf(a0 + (a1 - a0) * t, b0 + (b1 - b0) * t), down) }
        inject(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), listOf(a1, b1), down)
        inject(MotionEvent.ACTION_UP, listOf(a1), down)
    }
    private fun state() = onMain { overlay!!.let { Triple(it.functionsStale, it.preparedFunctions?.renderRevision ?: 0L, it.viewportTransform.safeScale) } }
    private fun waitFresh(timeout: Long = 60_000): Double {
        val t = System.nanoTime()
        while (state().first || state().second == 0L) { check(System.nanoTime() - t < timeout * 1_000_000) { "never fresh" }; SystemClock.sleep(10) }
        return (System.nanoTime() - t) / 1e6
    }

    @Test fun pansAndPinchesKeepFunctionsCurrentAndSmooth() {
        val fixture = DeviceTestFixture()
        val testId = "MATH-VIEWPORT-PERF-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Math perf")
        val repository = NoteContentRepository(context, StrokeManager())
        val page = runBlocking { repository.ensureDefaultMathWorkspacePage(noteId) }!!
        val inputs = listOf("y=x^2", "y=\\sin(x)", "y=\\tan(x)",
            "y=\\frac{\\sin(x^2)}{x}+\\sqrt{\\left|x\\right|}\\cos(3x)-\\ln(x^2+1)",
            "y=\\sin(x)\\cos(x^2)\\tan(x^3)+\\frac{x^5-3x}{x^2-4}+e^{\\sin(x)}",
            // Its equation label is wider than the screen.
            "y=\\frac{\\sin(x^2)}{x}+\\sqrt{\\left|x\\right|}\\cos(3x)-\\ln(x^2+1)+\\tan(x)\\cdot e^{\\sin(x)}+\\frac{x^3}{x^4+1}-\\cos(\\frac{x}{3})")
        val widgets = inputs.mapIndexed { i, input -> normalizeMathWorkspaceWidget(createMathFunctionWidget(input = input, label = "f$i",
            preparedInput = ParsedGraphInput(input.substringAfter("="), "x", GraphOrientation.Y_OF_X))).copy(id = i + 1L, workspaceId = page.workspaceId, workspacePageId = page.workspacePageId) }
        runBlocking { repository.saveMathWorkspaceContent(noteId, page.workspaceId, page.workspacePageId, widgets) }
        val out = JSONObject()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            device.wait(Until.findObject(By.text("Math perf")), 20_000)!!.click()
            device.wait(Until.findObject(By.desc(context.getString(R.string.canvas_more_options))), 30_000)!!.click()
            device.wait(Until.findObject(By.text(context.getString(R.string.canvas_menu_math_workspace))), 10_000)!!.click()
            val opened = System.nanoTime()
            device.wait(Until.hasObject(By.text(context.getString(R.string.math_toolbar_point))), 20_000)
            val deadline = System.nanoTime() + 20_000_000_000L
            while (overlay == null && System.nanoTime() < deadline) {
                scenario.onActivity { activity -> overlay = views(activity.window.decorView).filter { it.isShown && it.width > 0 }.maxByOrNull { it.width * it.height } }
                if (overlay == null) SystemClock.sleep(20)
            }
            waitFresh()
            out.put("firstDrawMs", (System.nanoTime() - opened) / 1e6)
            assertEquals("every function drawn", inputs.size, onMain { overlay!!.preparedFunctions!!.functionCount })
            val w = device.displayWidth.toFloat(); val h = device.displayHeight.toFloat()
            val a = Offset(w * .3f, h * .6f)
            fun measure(name: String, g: () -> Unit) {
                shell("dumpsys gfxinfo ${context.packageName} reset")
                val stale = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
                val running = java.util.concurrent.atomic.AtomicBoolean(true)
                val poll = Thread { while (running.get()) { runCatching { stale += state().first }; SystemClock.sleep(16) } }.apply { start() }
                val issued0 = com.lavacrafter.notes.math.MathComputedGeometry.issuedSegments
                val t0 = System.nanoTime()
                try { g() } finally { running.set(false); poll.join() }
                val gestureMs = (System.nanoTime() - t0) / 1e6
                val issued = com.lavacrafter.notes.math.MathComputedGeometry.issuedSegments - issued0
                val settle = waitFresh()
                val gfx = shell("dumpsys gfxinfo ${context.packageName}")
                fun g(label: String) = Regex("$label: ?([^\\n]+)").find(gfx)?.groupValues?.get(1)?.trim()
                out.put(name, JSONObject().put("gestureMs", gestureMs).put("settleMs", settle).put("scale", state().third)
                    .put("frames", g("Total frames rendered")).put("janky", g("Janky frames")).put("p50", g("50th percentile"))
                    .put("p90", g("90th percentile")).put("p99", g("99th percentile"))
                    .put("slowUi", g("Number Slow UI thread")).put("slowDraw", g("Number Slow issue draw commands")).put("deadline", g("Number Frame deadline missed"))
                    .put("gpu50", g("50th gpu percentile")).put("gpu90", g("90th gpu percentile"))
                    .put("issuedSegments", issued).put("staleFraction", stale.count { it }.toDouble() / stale.size.coerceAtLeast(1)))
            }
            fun pan(d: Offset) { val b = a + Offset(300f, 0f); gesture(a, a + d, b, b + d, steps = 120) }
            // The second finger starts clear of the system's edge-gesture zone, which swallows it (and
            // the first finger's lift then reads as a tap on whatever it is on).
            fun pinchOut() { val far = Offset(w * .85f, a.y); gesture(a, a, far, a + (far - a) * .3f, steps = 60) }
            measure("pan-default") { pan(Offset(-w * .5f, 0f)) }
            var n = 0
            while (state().third > .3f && n < 8) { n++; measure("pinch-out-$n") { pinchOut() } }
            measure("pan-low") { pan(Offset(-w * .5f, 0f)) }
            measure("pan-low-2") { pan(Offset(w * .5f, h * .15f)) }
            instrumentation.uiAutomation.takeScreenshot()?.let { bmp ->
                File(context.getExternalFilesDir(null), "e2e/math-viewport-performance").apply { mkdirs() }.resolve("low.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        File(context.getExternalFilesDir(null), "e2e/math-viewport-performance").apply { mkdirs() }.resolve("perf.json").writeText(out.toString(2))
        // Pinch-outs reached the smallest zoom; every gesture moved the view without fading the curves,
        // geometry was current within half a second of each gesture, and frames kept up.
        assertEquals(.25, out.getJSONObject("pan-low").getDouble("scale"), 1e-3)
        val gestures = out.keys().asSequence().filter { it != "firstDrawMs" }.toList()
        for (name in gestures) {
            val g = out.getJSONObject(name)
            assertEquals("$name faded", 0.0, g.getDouble("staleFraction"), 0.0)
            assertTrue("$name settled after ${g.getDouble("settleMs")}ms", g.getDouble("settleMs") < 500)
            val frames = g.getString("frames").toInt()
            // Frame times rather than "deadline missed": at 120 Hz that counts frames well under 16 ms
            // (most of a pan over an empty page). Slow draw commands are the curves' share.
            val p90 = g.getString("p90").removeSuffix("ms").toInt()
            val slowDraw = g.getString("slowDraw").toInt()
            assertTrue("$name drew $frames frames", frames >= 30)
            assertTrue("$name p90 ${p90}ms", p90 <= 33)
            assertTrue("$name issued slow draw commands in $slowDraw of $frames frames", slowDraw <= frames / 10)
        }
        assertTrue("first draw ${out.getDouble("firstDrawMs")}ms", out.getDouble("firstDrawMs") < 3_000)
    }
}
