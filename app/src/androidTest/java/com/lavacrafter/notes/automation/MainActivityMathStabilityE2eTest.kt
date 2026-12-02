// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.Bitmap
import android.graphics.RectF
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
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.GraphOrientation
import com.lavacrafter.notes.math.MathMeasurementDisplayMode
import com.lavacrafter.notes.math.MathOverlayView
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.ParsedGraphInput
import com.lavacrafter.notes.math.normalizeMathWorkspaceWidget
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P8-4 (user feedback): functions zoomed out must not jitter, still or while panning. Measured with real frames (no Compose test rule). Each test writes its
 * numbers to files/e2e/math-stability/<test>.json before asserting.
 */
class MainActivityMathStabilityE2eTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val main = Handler(Looper.getMainLooper())
    private val out = File(context.getExternalFilesDir(null), "e2e/math-stability").apply { mkdirs() }

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null; val latch = CountDownLatch(1)
        main.post { try { result = block() } finally { latch.countDown() } }
        check(latch.await(10, TimeUnit.SECONDS)) { "main thread busy" }
        @Suppress("UNCHECKED_CAST") return result as T
    }
    private fun <T : View> views(view: View, type: Class<T>): List<T> = when {
        type.isInstance(view) -> listOf(type.cast(view)!!)
        view is ViewGroup -> (0 until view.childCount).flatMap { views(view.getChildAt(it), type) }
        else -> emptyList()
    }
    private fun inject(action: Int, points: List<Offset>, down: Long) {
        val properties = Array(points.size) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = points.map { p -> MotionEvent.PointerCoords().apply { x = p.x; y = p.y; pressure = 1f; size = 1f } }.toTypedArray()
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, points.size, properties, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        try { instrumentation.uiAutomation.injectInputEvent(event, true) } finally { event.recycle() }
    }
    /** Two fingers: a pan when they move together, a pinch when they move apart. */
    private fun gesture(a0: Offset, a1: Offset, b0: Offset, b1: Offset, steps: Int, stepMillis: Long = 8) {
        val down = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, listOf(a0), down)
        inject(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), listOf(a0, b0), down)
        for (s in 1..steps) { SystemClock.sleep(stepMillis); val t = s / steps.toFloat(); inject(MotionEvent.ACTION_MOVE, listOf(a0 + (a1 - a0) * t, b0 + (b1 - b0) * t), down) }
        inject(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), listOf(a1, b1), down)
        inject(MotionEvent.ACTION_UP, listOf(a1), down)
    }
    private val w get() = device.displayWidth.toFloat()
    private val h get() = device.displayHeight.toFloat()
    private fun pinchOut(at: Offset) { val far = Offset(w * .85f, at.y); gesture(at, at, far, at + (far - at) * .3f, steps = 60) }
    private fun pan(at: Offset, d: Offset) { val b = at + Offset(300f, 0f); gesture(at, at + d, b, b + d, steps = 90) }

    private fun screenshot(name: String): Bitmap {
        val bmp = instrumentation.uiAutomation.takeScreenshot()!!
        File(out, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return bmp
    }
    /** Pixels inside [r] (screen) that differ clearly between two screenshots, sampled every second pixel. */
    private fun changed(a: Bitmap, b: Bitmap, r: RectF): Int {
        var n = 0
        var y = r.top.toInt().coerceAtLeast(0)
        while (y < r.bottom.toInt().coerceAtMost(a.height)) {
            var x = r.left.toInt().coerceAtLeast(0)
            while (x < r.right.toInt().coerceAtMost(a.width)) {
                val p = a.getPixel(x, y); val q = b.getPixel(x, y)
                if (abs((p shr 16 and 255) - (q shr 16 and 255)) + abs((p shr 8 and 255) - (q shr 8 and 255)) + abs((p and 255) - (q and 255)) > 90) n++
                x += 2
            }
            y += 2
        }
        return n
    }

    /** Polls [revision] for [millis] with screenshots at the start, middle and end: preparations and changed pixels while still. */
    private fun still(name: String, region: RectF, millis: Long = 3_000, revision: () -> Long): JSONObject {
        val revisions = linkedSetOf(revision())
        val first = screenshot("$name-still-0.png")
        val start = SystemClock.uptimeMillis()
        var middle: Bitmap? = null
        while (SystemClock.uptimeMillis() - start < millis) {
            revisions += revision()
            if (middle == null && SystemClock.uptimeMillis() - start > millis / 2) middle = screenshot("$name-still-1.png")
            SystemClock.sleep(30)
        }
        val last = screenshot("$name-still-2.png")
        return JSONObject().put("preparations", revisions.size - 1).put("changedPixels", JSONArray(listOf(changed(first, middle!!, region), changed(middle, last, region))))
    }

    /** A function as the function form builds it, on [page], with its labels always shown. */
    private fun functionOnPage(input: String, id: Long, page: com.lavacrafter.notes.data.MathWorkspacePageData): MathWidget {
        val parsed = ParsedGraphInput(input.substringAfter("="), "x", GraphOrientation.Y_OF_X)
        val request = com.lavacrafter.notes.math.MathEditorRequest(com.lavacrafter.notes.math.MathEditorOperation.FUNCTION,
            com.lavacrafter.notes.math.MathPoint(0.0, 0.0), expression = input,
            preparedGraph = com.lavacrafter.notes.math.PreparedGraphInput(input, "x", parsed))
        val built = com.lavacrafter.notes.math.buildMathWidgetsFromRequest(request, emptyList(), solver = com.lavacrafter.notes.math.PureGeometryOnly).single()
        return normalizeMathWorkspaceWidget(built).copy(id = id, workspaceId = page.workspaceId, workspacePageId = page.workspacePageId,
            measurementDisplayMode = MathMeasurementDisplayMode.ALWAYS_ON)
    }

    @Test fun zoomedOutFunctionsStayStillAndKeepTheirSamplesWhilePanning() {
        val fixture = DeviceTestFixture()
        val testId = "MATH-STABILITY-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Math stability")
        val repository = NoteContentRepository(context, StrokeManager())
        val page = runBlocking { repository.ensureDefaultMathWorkspacePage(noteId) }!!
        // Page units are document pixels: amplitudes and periods that stay visible, and fall near a pixel, zoomed out.
        val inputs = listOf("y=200\\sin(\\frac{x}{5})", "y=300\\sin(\\frac{x}{40})", "y=\\frac{x^2}{400}", "y=100\\tan(\\frac{x}{60})")
        val widgets = inputs.mapIndexed { i, input -> functionOnPage(input, i + 1L, page) }
        runBlocking { repository.saveMathWorkspaceContent(noteId, page.workspaceId, page.workspacePageId, widgets) }
        val report = JSONObject()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            device.wait(Until.findObject(By.text("Math stability")), 20_000)!!.click()
            device.wait(Until.findObject(By.desc(context.getString(R.string.canvas_more_options))), 30_000)!!.click()
            device.wait(Until.findObject(By.text(context.getString(R.string.canvas_menu_math_workspace))), 10_000)!!.click()
            device.wait(Until.hasObject(By.text(context.getString(R.string.math_toolbar_point))), 20_000)
            var overlay: MathOverlayView? = null
            val deadline = SystemClock.uptimeMillis() + 20_000
            while (overlay == null && SystemClock.uptimeMillis() < deadline) {
                scenario.onActivity { a -> overlay = views(a.window.decorView, MathOverlayView::class.java).filter { it.isShown && it.width > 0 }.maxByOrNull { it.width * it.height } }
                if (overlay == null) SystemClock.sleep(20)
            }
            val view = overlay!!
            fun revision() = onMain { view.preparedFunctions?.renderRevision ?: 0L }
            fun fresh() { val t = SystemClock.uptimeMillis(); while (onMain { view.functionsStale } || revision() == 0L) { check(SystemClock.uptimeMillis() - t < 60_000) { "never fresh" }; SystemClock.sleep(10) }; SystemClock.sleep(300) }
            fun samples(): List<Double> = onMain {
                val widget = view.mathWidgets.first { it.id == 1L }
                view.preparedFunctions?.geometryFor(widget, widget.geoObjects.first { it is GeoObject.FunctionGraph })?.samples?.map { it.x } ?: emptyList()
            }
            val region = onMain { IntArray(2).also(view::getLocationOnScreen).let { RectF(it[0].toFloat(), it[1].toFloat(), it[0] + view.width.toFloat(), it[1] + view.height.toFloat()) } }
            fresh()
            val at = Offset(w * .3f, h * .6f)
            var n = 0
            while (onMain { view.viewportTransform.safeScale } > .3f && n < 8) { n++; pinchOut(at); fresh() }
            report.put("scale", onMain { view.viewportTransform.safeScale }.toDouble())
            report.put("still", still("page", region) { revision() })
            // Slow pans past the prepared margin: the samples of a new preparation should fall on the old ones.
            val shared = JSONArray()
            var before = samples()
            report.put("functions", onMain { view.preparedFunctions?.functionCount ?: 0 })
            report.put("samples", before.size)
            repeat(5) { i ->
                pan(at, Offset(-w * .3f, if (i % 2 == 0) h * .05f else -h * .05f)); fresh()
                val after = samples()
                if (before.isEmpty() || after.isEmpty()) { before = after; return@repeat }
                val lo = maxOf(before.first(), after.first()); val hi = minOf(before.last(), after.last())
                val old = before.filter { it in lo..hi }.map { Math.round(it * 1e6) }.toHashSet()
                val overlapping = after.filter { it in lo..hi }
                shared.put(JSONObject().put("revision", revision()).put("overlap", overlapping.size)
                    .put("onOldSamples", if (overlapping.isEmpty()) 1.0 else overlapping.count { Math.round(it * 1e6) in old }.toDouble() / overlapping.size))
                before = after
            }
            report.put("pans", shared)
            report.put("stillAfterPans", still("page-after-pans", region) { revision() })
            report.put("labels", JSONArray(onMain { view.drawnLabelBoxes }.map { "${it.first} ${it.second.toShortString()}" }))
        }
        File(out, "page.json").writeText(report.toString(2))
        for (key in listOf("still", "stillAfterPans")) {
            val still = report.getJSONObject(key)
            assertEquals("$key: preparations while still", 0, still.getInt("preparations"))
            val pixels = still.getJSONArray("changedPixels")
            for (i in 0 until pixels.length()) assertTrue("$key: pixels changed while still ${pixels.getInt(i)}", pixels.getInt(i) <= 20)
        }
        val pans = report.getJSONArray("pans")
        for (i in 0 until pans.length()) {
            val pan = pans.getJSONObject(i)
            assertTrue("pan $i: new samples off the old grid $pan", pan.getDouble("onOldSamples") >= .9)
        }
    }
}
