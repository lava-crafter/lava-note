// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect as AndroidRect
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.AppPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.FileOutputStream

/**
 * #165: while the canvas scrolls, an image must stay glued to the ink. A thick ink line sits above a
 * checkerboard image; every screenshot taken right after a MOVE measures image-top minus ink-line
 * (px). The static value is the reference; any frame that differs means the image moved a frame
 * before/after the ink.
 */
@LargeTest
class MainActivityContentScrollAlignmentE2eTest {
    @get:Rule
    val composeRule = createFreshMainActivityComposeRule()

    private var originalStylusOnly: Boolean? = null

    @After
    fun restoreStylusOnlyPreference() {
        originalStylusOnly?.let { original -> runBlocking { AppPreferences(composeRule.activity).setStylusOnly(original) } }
    }

    @Test
    fun imageStaysAlignedWithInkWhileScrollingSlowly() {
        val r = run("I165-SLOW", stepPx = 12f, steps = 24, rounds = 4)
        assertTrue("image misaligned with ink while scrolling: ${r.summary}", r.bad == 0)
    }

    @Test
    fun imageStaysAlignedWithInkWhileScrollingFast() {
        val r = run("I165-FAST", stepPx = 36f, steps = 10, rounds = 4)
        assertTrue("image misaligned with ink while scrolling: ${r.summary}", r.bad == 0)
    }

    @Test
    fun imageStaysAlignedWithInkAfterAFling() {
        val r = run("I165-FLING", stepPx = 36f, steps = 10, rounds = 4, fling = true)
        assertTrue("image misaligned with ink after a fling: ${r.summary}", r.bad == 0)
    }

    /**
     * Leave the note right after a fling release, so the stop can arrive while the canvas is not shown
     * (CanvasRuntimeState.Suspended skips the content-view stop update), then come back: images and
     * math must line up with the ink again.
     */
    @Test
    fun imageStaysAlignedWithInkAfterLeavingDuringAFling() {
        val r = run("I165-SUSPEND", stepPx = 36f, steps = 10, rounds = 2, fling = true, leaveAfterRelease = true)
        assertTrue("image misaligned with ink after returning to the note: ${r.summary}", r.bad == 0)
    }

    /**
     * Home right after a fling release: the activity stops, the canvas stays attached but turns
     * CanvasRuntimeState.Suspended, so the stop can reach a suspended host. Back in front, images must
     * line up with the ink.
     */
    @Test
    fun imageStaysAlignedWithInkAfterBackgroundingDuringAFling() {
        val r = run("I165-HOME", stepPx = 36f, steps = 10, rounds = 2, fling = true, backgroundAfterRelease = true)
        assertTrue("image misaligned with ink after returning to the app: ${r.summary}", r.bad == 0)
    }

    private data class Result(val bad: Int, val summary: String)

    private fun run(
        testId: String, stepPx: Float, steps: Int, rounds: Int, fling: Boolean = false, leaveAfterRelease: Boolean = false,
        backgroundAfterRelease: Boolean = false,
    ): Result {
        val fixture = DeviceTestFixture()
        fixture.reset(TestRun.runId, testId)
        val preferences = AppPreferences(fixture.context)
        originalStylusOnly = runBlocking { preferences.isStylusOnly.first() }
        runBlocking { preferences.setStylusOnly(InstrumentationRegistry.getArguments().getString("stylusOnly") != "false") }
        val noteId = fixture.seedNote(TestRun.runId, testId, "Image scroll $testId")
        fixture.seedCheckerboardImages(noteId, listOf(0), imageSizePx = 2_048, checkerSizePx = 16, xOnPage = 150f, yOnPage = 620f, width = 700f, height = 700f)
        fixture.seedStrokes(noteId, listOf((0..40).map { Offset(120f + it * 22f, 540f) }), width = 14f)
        composeRule.waitUntil(15_000L) { composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) { composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() }
        composeRule.waitForIdle()
        SystemClock.sleep(3_000L)
        val surface = composeRule.onAllNodesWithTag("canvas-surface")[0].fetchSemanticsNode().boundsInRoot
        val toolbar = composeRule.onAllNodesWithTag("canvas-toolbar")[0].fetchSemanticsNode().boundsInRoot
        val origin = IntArray(2).also { composeRule.activity.window.decorView.getLocationOnScreen(it) }
        val area = AndroidRect((origin[0] + surface.left).toInt() + 20, (origin[1] + maxOf(surface.top, toolbar.bottom)).toInt() + 20,
            (origin[0] + surface.right).toInt() - 260, (origin[1] + surface.bottom).toInt() - 20)
        val outDir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "i165/$testId").apply { mkdirs() }

        pinchOut(Offset(area.exactCenterX(), area.exactCenterY()))
        SystemClock.sleep(3_000L)
        dumpContentViews("$testId still")
        val still = screenshot()
        save(still, File(outDir, "00-still.png"))
        val strip = findStrip(still, area) ?: error("no checkerboard found in the still frame (see 00-still.png)")
        val ref = measure(still, strip, area) ?: error("could not measure ink line + image edge in the still frame")
        val d0 = ref.second - ref.first
        Log.i(TAG, "$testId strip=$strip ink=${ref.first} imageTop=${ref.second} d0=$d0")
        still.recycle()

        var samples = 0; var bad = 0; var unmeasured = 0; var maxDev = 0; var saved = 0
        val devs = mutableListOf<Int>()
        val inkYs = mutableListOf<Int>()
        val lateDevs = mutableListOf<Int>()
        val x = (strip.first - 300).toFloat().coerceAtLeast(area.left + 40f)
        repeat(rounds) { round ->
            // Down the page then back up, finger down the whole time; shoot right after every MOVE.
            val dir = if (round % 2 == 0) -1f else 1f
            val startY = if (dir < 0) area.bottom - 300f else area.top + 400f
            val inj: PanInjector = if (InstrumentationRegistry.getArguments().getString("twoFinger") == "true") TwoFingerInjector() else FingerInjector()
            inj.send(MotionEvent.ACTION_DOWN, Offset(x, startY))
            // Get past touch slop first, with real-time spacing like a finger.
            for (j in 1..4) { SystemClock.sleep(16L); inj.send(MotionEvent.ACTION_MOVE, Offset(x, startY + dir * 12f * j)) }
            val base = 48f
            for (i in 1..steps) {
                SystemClock.sleep(16L)
                inj.send(MotionEvent.ACTION_MOVE, Offset(x, startY + dir * (base + stepPx * i)))
            }
            // Finger still down at the end of the pan, then lifted: both states must keep the alignment.
            // A fling releases while the finger is still moving, so no hold and no "held" frame.
            if (!fling) SystemClock.sleep(400L)
            dumpContentViews("$testId r$round held")
            val held = screenshot()
            samples++
            val mh = if (fling) null else measure(held, strip, area)
            if (fling) samples-- else if (mh == null) unmeasured++ else {
                val dev = (mh.second - mh.first) - d0
                devs += dev; inkYs += mh.first
                if (kotlin.math.abs(dev) > maxDev) maxDev = kotlin.math.abs(dev)
                if (kotlin.math.abs(dev) >= TOLERANCE_PX) { bad++; save(held, File(outDir, "10-r$round-held-dev$dev.png")) }
            }
            held.recycle()
            inj.send(MotionEvent.ACTION_UP, Offset(x, startY + dir * (base + stepPx * steps)))
            if (leaveAfterRelease) {
                SystemClock.sleep(50L)
                composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
                composeRule.waitUntil(15_000L) { composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty() }
                dumpContentViews("$testId r$round away")
                SystemClock.sleep(4_000L)
                composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
                composeRule.waitUntil(30_000L) { composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() }
                composeRule.waitForIdle()
            }
            if (backgroundAfterRelease) {
                val instrumentation = InstrumentationRegistry.getInstrumentation()
                SystemClock.sleep(50L)
                androidx.test.uiautomator.UiDevice.getInstance(instrumentation).pressHome()
                SystemClock.sleep(4_000L)
                dumpContentViews("$testId r$round away")
                val activity = composeRule.activity
                instrumentation.targetContext.startActivity(
                    android.content.Intent(activity, activity.javaClass)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                )
                composeRule.waitUntil(30_000L) { composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() }
                composeRule.waitForIdle()
            }
            SystemClock.sleep(if (fling) 4_000L else 1_500L)
            dumpContentViews("$testId r$round rest")
            val rest = screenshot()
            samples++
            val mr = measure(rest, strip, area)
            if (mr == null) unmeasured++ else {
                val dev = (mr.second - mr.first) - d0
                devs += dev; inkYs += mr.first
                if (kotlin.math.abs(dev) > maxDev) maxDev = kotlin.math.abs(dev)
                if (kotlin.math.abs(dev) >= TOLERANCE_PX) { bad++; save(rest, File(outDir, "20-r$round-rest-dev$dev.png")) }
            }
            rest.recycle()
            // Does the image ever catch up? Look again after a longer rest.
            SystemClock.sleep(5_000L)
            val late = screenshot()
            val ml = measure(late, strip, area)
            lateDevs += if (ml == null) Int.MIN_VALUE else (ml.second - ml.first) - d0
            late.recycle()
        }
        val summary = "d0=$d0 samples=$samples unmeasured=$unmeasured bad=$bad maxDev=$maxDev inkYRange=${inkYs.minOrNull()}..${inkYs.maxOrNull()} inkYs=$inkYs devs=$devs lateDevs=$lateDevs"
        Log.i(TAG, "$testId $summary")
        assertTrue("too few frames could be measured: $summary", unmeasured * 2 <= samples)
        return Result(bad, summary)
    }

    /** x range (150 px wide) with the most checker-like rows. */
    private fun findStrip(bitmap: Bitmap, area: AndroidRect): IntRange? {
        var best: IntRange? = null; var bestRows = 0
        var x0 = area.left
        while (x0 + 150 <= area.right) {
            val rows = (area.top until area.bottom step 2).count { y -> val f = darkFraction(bitmap, x0 until x0 + 150, y); f in 0.25..0.75 }
            if (rows > bestRows) { bestRows = rows; best = x0 until x0 + 150 }
            x0 += 50
        }
        return if (bestRows >= 40) best else null
    }

    /** (ink line centre y, image top y) or null. */
    private fun measure(bitmap: Bitmap, strip: IntRange, area: AndroidRect): Pair<Int, Int>? {
        var inkStart = -1; var inkEnd = -1; var imageTop = -1
        var run = 0
        for (y in area.top until area.bottom) {
            val f = darkFraction(bitmap, strip, y)
            if (inkEnd < 0 || y <= inkEnd + 1) {
                // Ink line first (above the image); toolbar rows before it are not solid.
                if (f >= 0.95) { if (inkStart < 0) inkStart = y; inkEnd = y }
                continue
            }
            if (y < inkEnd + 4) continue
            if (imageTop < 0 && f in 0.2..0.8) { run++; if (run >= 10) imageTop = y - 9 } else if (f !in 0.2..0.8) run = 0
        }
        if (inkStart < 0 || imageTop < 0) return null
        return ((inkStart + inkEnd) / 2) to imageTop
    }

    private fun darkFraction(bitmap: Bitmap, xs: IntRange, y: Int): Double {
        var dark = 0; var n = 0
        var x = xs.first
        while (x <= xs.last) { if (luma(bitmap.getPixel(x, y)) < DARK) dark++; n++; x += 2 }
        return dark.toDouble() / n
    }

    private fun luma(color: Int): Int = (Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114) / 1000
    private fun screenshot(): Bitmap = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())

    /** App-private only (pull with adb); no shared-storage copy, which also needs API 29+ RELATIVE_PATH. */
    private fun save(bitmap: Bitmap, file: File) {
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Reflection dump of every CanvasDocumentContentView: what transform it holds vs what the ink layer shows. */
    private fun dumpContentViews(tag: String) {
        composeRule.runOnUiThread {
            fun walk(v: android.view.View) {
                if (v.javaClass.name.endsWith("CanvasDocumentContentView")) {
                    fun field(name: String): Any? = runCatching {
                        v.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(v)
                    }.getOrNull()
                    val snap = field("snapshot")
                    val snapViewport = runCatching {
                        val vp = snap!!.javaClass.getMethod("getViewport").invoke(snap)
                        vp!!.javaClass.getMethod("getTransform").invoke(vp).toString()
                    }.getOrNull()
                    Log.i(TAG, "$tag content-view presented=${field("presentedViewportTransform")} sceneTransform=$snapViewport " +
                        "visibleRect=${field("visibleDocumentRect")} tx=${v.translationX},${v.translationY} scale=${v.scaleX} shown=${v.isShown} " +
                        "bounds=${v.left},${v.top},${v.right},${v.bottom}")
                }
                if (v.javaClass.name.endsWith("HistoryCanvasView")) {
                    val vt = runCatching { v.javaClass.getDeclaredField("viewportTransform").apply { isAccessible = true }.get(v) }.getOrNull()
                    val pt = runCatching { v.javaClass.getDeclaredField("presentedViewportTransform").apply { isAccessible = true }.get(v) }.getOrNull()
                    Log.i(TAG, "$tag history-view viewport=$vt presented=$pt tx=${v.translationX},${v.translationY}")
                }
                (v as? android.view.ViewGroup)?.let { g -> for (i in 0 until g.childCount) walk(g.getChildAt(i)) }
            }
            walk(composeRule.activity.window.decorView)
        }
    }

    private fun pinchOut(center: Offset) {
        val downTime = SystemClock.uptimeMillis()
        fun send(action: Int, half: Float, count: Int) {
            SystemClock.sleep(16L)
            val props = Array(count) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val coords = Array(count) { i -> MotionEvent.PointerCoords().apply { x = center.x + if (i == 0) -half else half; y = center.y; pressure = 0.7f; size = 0.1f } }
            val e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, count, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { assertTrue(InstrumentationRegistry.getInstrumentation().uiAutomation.injectInputEvent(e, true)) } finally { e.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, 100f, 1)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 100f, 2)
        for (step in 1..10) send(MotionEvent.ACTION_MOVE, 100f + step * 22f, 2)
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 320f, 2)
        send(MotionEvent.ACTION_UP, 320f, 1)
        composeRule.waitForIdle()
    }

    /** Two fingers moving together (a two-finger pan), 160 px apart. */
    private interface PanInjector { fun send(action: Int, p: Offset) }

    private class TwoFingerInjector : PanInjector {
        private val downTime = SystemClock.uptimeMillis()
        private fun send(action: Int, a: Offset, b: Offset, count: Int) {
            val props = Array(count) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val coords = Array(count) { i -> val p = if (i == 0) a else b
                MotionEvent.PointerCoords().apply { x = p.x; y = p.y; pressure = 0.7f; size = 0.1f } }
            val e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, count, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { assertTrue(InstrumentationRegistry.getInstrumentation().uiAutomation.injectInputEvent(e, true)) } finally { e.recycle() }
        }
        override fun send(action: Int, p: Offset) {
            val a = Offset(p.x - 80f, p.y); val b = Offset(p.x + 80f, p.y)
            when (action) {
                MotionEvent.ACTION_DOWN -> { send(MotionEvent.ACTION_DOWN, a, b, 1); send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), a, b, 2) }
                MotionEvent.ACTION_UP -> { send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), a, b, 2); send(MotionEvent.ACTION_UP, a, b, 1) }
                else -> send(action, a, b, 2)
            }
        }
    }

    private class FingerInjector : PanInjector {
        private val downTime = SystemClock.uptimeMillis()
        override fun send(action: Int, p: Offset) {
            val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val coords = MotionEvent.PointerCoords().apply { x = p.x; y = p.y; pressure = 0.7f; size = 0.1f }
            val e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { assertTrue(InstrumentationRegistry.getInstrumentation().uiAutomation.injectInputEvent(e, true)) } finally { e.recycle() }
        }
    }

    private companion object {
        const val TAG = "I165E2E"
        const val DARK = 90
        const val TOLERANCE_PX = 3
    }
}
