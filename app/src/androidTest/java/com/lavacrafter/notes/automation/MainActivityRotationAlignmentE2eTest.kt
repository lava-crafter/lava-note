// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect as AndroidRect
import android.graphics.RectF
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
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.FileOutputStream

/**
 * Turning the device must not move images or math away from the ink. A thick ink line sits above a
 * checkerboard image, with a math embed below; the distances from the ink line to the image and to the
 * embed's axis line, in page units, are measured in portrait, in landscape and in portrait again. The app turns itself
 * (requested orientation), so no device setting changes.
 */
@LargeTest
class MainActivityRotationAlignmentE2eTest {
    @get:Rule
    val composeRule = createFreshMainActivityComposeRule()

    private var originalStylusOnly: Boolean? = null

    @After
    fun restore() {
        composeRule.runOnUiThread { composeRule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        originalStylusOnly?.let { original -> runBlocking { AppPreferences(composeRule.activity).setStylusOnly(original) } }
    }

    @Test
    fun imagesAndMathStayWithTheInkWhenTheDeviceTurns() = runRotation("ROTATE") { _, _ -> }

    @Test
    fun imagesAndMathStayWithTheInkWhenTheDeviceTurnsZoomedIn() = runRotation("ROTATE-ZOOM") { area, capture ->
        pinchOut(Offset(area.exactCenterX(), area.exactCenterY()))
        SystemClock.sleep(2_000L)
        capture("0b-portrait-zoomed")
    }

    @Test
    fun imagesAndMathStayWithTheInkWhenTheDeviceTurnsAfterScrolling() = runRotation("ROTATE-SCROLL") { area, capture ->
        pan(area, dy = -300f)
        SystemClock.sleep(2_000L)
        capture("0b-portrait-scrolled")
    }

    /**
     * Reported by hand: at the smallest zoom, fling and turn the device while the canvas still moves; images
     * showed outside the page. Several pages, so the smallest zoom still scrolls.
     */
    @Test
    fun imagesAndMathStayWithTheInkWhenTheDeviceTurnsDuringAFling() =
        runRotation("ROTATE-FLING", pageCount = 6, turnDuringFling = true) { area, capture ->
            pinch(Offset(area.exactCenterX(), area.exactCenterY()), fromHalf = 400f, toHalf = 40f)
            SystemClock.sleep(2_000L)
            capture("0b-portrait-smallest-zoom")
        }

    private fun runRotation(
        testId: String,
        pageCount: Int = 1,
        /** Fling just before each turn, so the device turns while the canvas still moves. */
        turnDuringFling: Boolean = false,
        before: (AndroidRect, (String) -> Unit) -> Unit,
    ) {
        val fixture = DeviceTestFixture()
        fixture.reset(TestRun.runId, testId)
        val preferences = AppPreferences(fixture.context)
        originalStylusOnly = runBlocking { preferences.isStylusOnly.first() }
        // A finger pans instead of drawing.
        runBlocking { preferences.setStylusOnly(true) }
        val noteId = if (pageCount > 1) fixture.seedMultiPageNote(TestRun.runId, testId, "Rotation $testId", pageCount)
            else fixture.seedNote(TestRun.runId, testId, "Rotation $testId")
        fixture.seedCheckerboardImages(noteId, listOf(0), imageSizePx = 1_024, checkerSizePx = 32, xOnPage = INK_LEFT + 30f, yOnPage = INK_Y + 30f, width = 300f, height = 300f)
        fixture.seedStrokes(noteId, listOf((0..20).map { Offset(INK_LEFT + it * 20f, INK_Y) }), width = 10f)
        fixture.seedMathEmbed(noteId, RectF(INK_LEFT, INK_Y + 400f, INK_LEFT + 300f, INK_Y + 580f))
        composeRule.waitUntil(15_000L) { composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) { composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() }
        composeRule.waitForIdle()
        SystemClock.sleep(3_000L)
        val outDir = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "test-artifacts/rotation/$testId").apply { mkdirs() }

        val states = mutableListOf<Pair<String, Measure?>>()
        fun capture(name: String) {
            dumpViews("$testId $name")
            val shot = screenshot()
            save(shot, File(outDir, "$name.png"))
            val measured = measure(shot, contentArea())
            Log.i(TAG, "$testId $name area=${contentArea()} measure=$measured")
            states += name to measured
            shot.recycle()
        }

        capture("0-portrait")
        before(contentArea(), ::capture)
        if (turnDuringFling) fling(contentArea(), dy = -500f)
        turn(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)
        capture("1-landscape")
        pan(contentArea(), dy = -120f)
        SystemClock.sleep(2_000L)
        capture("1b-landscape-scrolled")
        if (turnDuringFling) fling(contentArea(), dy = 500f)
        turn(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)
        capture("2-portrait-again")
        pan(contentArea(), dy = 120f)
        SystemClock.sleep(2_000L)
        capture("2b-portrait-scrolled")

        val reference = requireNotNull(states.first().second) { "nothing measured in portrait: ${states.first()}" }
        val summary = states.joinToString { (name, m) -> "$name=$m" }
        Log.i(TAG, "$testId summary $summary")
        states.forEach { (name, m) ->
            if (m == null) return@forEach
            assertTrue("$name: image moved away from the ink ($summary)", kotlin.math.abs(m.imageDxPage - reference.imageDxPage) <= TOLERANCE_PAGE)
            assertTrue("$name: image moved away from the ink ($summary)", kotlin.math.abs(m.imageDyPage - reference.imageDyPage) <= TOLERANCE_PAGE)
            if (m.mathLeft >= 0 && reference.mathLeft >= 0) {
                // The scale comes from the ink line's length, about 1 % off; the embed is some 500 page units away.
                val tolerance = TOLERANCE_PAGE + 0.02f * kotlin.math.abs(reference.mathDyPage)
                assertTrue("$name: math moved away from the ink ($summary)", kotlin.math.abs(m.mathDxPage - reference.mathDxPage) <= tolerance)
                assertTrue("$name: math moved away from the ink ($summary)", kotlin.math.abs(m.mathDyPage - reference.mathDyPage) <= tolerance)
            }
        }
        assertTrue("too few states measured ($summary)", states.count { it.second != null } * 2 >= states.size)
    }

    private fun pan(area: AndroidRect, dy: Float) {
        // Clear of the fast-scroll bar at the right edge.
        val x = area.left + area.width() * 0.7f
        val startY = area.exactCenterY()
        val downTime = SystemClock.uptimeMillis()
        fun send(action: Int, y: Float) {
            val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val coords = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.7f; size = 0.1f }
            val e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { assertTrue(InstrumentationRegistry.getInstrumentation().uiAutomation.injectInputEvent(e, true)) } finally { e.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, startY)
        for (step in 1..20) { SystemClock.sleep(16L); send(MotionEvent.ACTION_MOVE, startY + dy * step / 20f) }
        // Held still before lifting, so the pan ends without a fling.
        SystemClock.sleep(300L)
        send(MotionEvent.ACTION_UP, startY + dy)
        composeRule.waitForIdle()
    }

    private fun pinchOut(center: Offset) = pinch(center, fromHalf = 100f, toHalf = 220f)

    /** Two fingers [fromHalf] px either side of [center], moved to [toHalf]: apart zooms in, together zooms out. */
    private fun pinch(center: Offset, fromHalf: Float, toHalf: Float) {
        val downTime = SystemClock.uptimeMillis()
        fun send(action: Int, half: Float, count: Int) {
            SystemClock.sleep(16L)
            val props = Array(count) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val coords = Array(count) { i -> MotionEvent.PointerCoords().apply { x = center.x + if (i == 0) -half else half; y = center.y; pressure = 0.7f; size = 0.1f } }
            val e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, count, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { assertTrue(InstrumentationRegistry.getInstrumentation().uiAutomation.injectInputEvent(e, true)) } finally { e.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, fromHalf, 1)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), fromHalf, 2)
        for (step in 1..10) send(MotionEvent.ACTION_MOVE, fromHalf + (toHalf - fromHalf) * step / 10f, 2)
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), toHalf, 2)
        send(MotionEvent.ACTION_UP, toHalf, 1)
        composeRule.waitForIdle()
    }

    /** A quick swipe released while moving: the canvas keeps moving (fling) after the finger lifts. Does not wait for it. */
    private fun fling(area: AndroidRect, dy: Float) {
        val x = area.left + area.width() * 0.7f
        val startY = area.exactCenterY() - dy / 2f
        val downTime = SystemClock.uptimeMillis()
        fun send(action: Int, y: Float) {
            val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val coords = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.7f; size = 0.1f }
            val e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { assertTrue(InstrumentationRegistry.getInstrumentation().uiAutomation.injectInputEvent(e, true)) } finally { e.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, startY)
        for (step in 1..6) { SystemClock.sleep(8L); send(MotionEvent.ACTION_MOVE, startY + dy * step / 6f) }
        send(MotionEvent.ACTION_UP, startY + dy)
    }

    private fun turn(orientation: Int) {
        composeRule.runOnUiThread { composeRule.activity.requestedOrientation = orientation }
        val wantLandscape = orientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        val turned = runCatching {
            composeRule.waitUntil(10_000L) {
                val view = composeRule.activity.window.decorView
                (view.width > view.height) == wantLandscape
            }
        }.isSuccess
        // Android 16 ignores an app's orientation request on large screens (ignoreOrientationRequest); the
        // app cannot turn itself there, so there is nothing to measure.
        assumeTrue("the system did not turn the app (orientation requests ignored on this screen)", turned)
        composeRule.waitForIdle()
        SystemClock.sleep(3_000L)
    }

    private fun contentArea(): AndroidRect {
        val surface = composeRule.onAllNodesWithTag("canvas-surface")[0].fetchSemanticsNode().boundsInRoot
        val toolbar = composeRule.onAllNodesWithTag("canvas-toolbar")[0].fetchSemanticsNode().boundsInRoot
        val origin = IntArray(2).also { composeRule.activity.window.decorView.getLocationOnScreen(it) }
        return AndroidRect((origin[0] + surface.left).toInt() + 10, (origin[1] + maxOf(surface.top, toolbar.bottom)).toInt() + 10,
            (origin[0] + surface.right).toInt() - 10, (origin[1] + surface.bottom).toInt() - 10)
    }

    /** Screen px per page unit from the ink line's length, and the image's top-left corner relative to the ink line's start, in page units. */
    data class Measure(
        val scale: Float, val inkLeft: Int, val inkY: Int, val imageLeft: Int, val imageTop: Int,
        /** The embed's axis line (y = 0 of its graph); -1 when not found. */
        val mathLeft: Int, val mathY: Int,
    ) {
        val imageDxPage: Float get() = (imageLeft - inkLeft) / scale
        val imageDyPage: Float get() = (imageTop - inkY) / scale
        val mathDxPage: Float get() = (mathLeft - inkLeft) / scale
        val mathDyPage: Float get() = (mathY - inkY) / scale
        override fun toString() = "Measure(scale=$scale ink=($inkLeft,$inkY) image=(%.1f,%.1f) math=(%.1f,%.1f))"
            .format(imageDxPage, imageDyPage, if (mathLeft < 0) Float.NaN else mathDxPage, if (mathLeft < 0) Float.NaN else mathDyPage)
    }

    private fun measure(bitmap: Bitmap, area: AndroidRect): Measure? {
        // The ink line: the first long run of dark pixels in a row that stays for several rows (it is thick).
        fun longRun(y: Int) = longestDarkRun(bitmap, area, y)?.takeIf { it.last - it.first >= 150 }
        var inkY = -1; var inkLeft = -1; var inkRight = -1
        for (y in area.top until area.bottom - 8) {
            val run = longRun(y) ?: continue
            if ((1..6).all { longRun(y + it) != null }) { inkY = y; inkLeft = run.first; inkRight = run.last; break }
        }
        // A line cut off at the edge gives a wrong scale.
        if (inkY < 0 || inkLeft <= area.left + 2 || inkRight >= area.right - 3) return null
        var inkBottom = inkY
        while (inkBottom + 1 < area.bottom && longRun(inkBottom + 1) != null) inkBottom++
        val inkCenter = (inkY + inkBottom) / 2
        // Ink line: 400 page units long plus its 10-unit width (round caps).
        val scale = (inkRight - inkLeft + 1) / (400f + 10f)
        // Image: below the line, the first row with a checker pattern; its top-left cell is black.
        var imageTop = -1
        for (y in inkBottom + 3 until area.bottom) {
            val fraction = darkFraction(bitmap, inkLeft until minOf(area.right, inkRight), y)
            if (fraction in 0.2..0.8) { imageTop = y; break }
        }
        if (imageTop < 0) return null
        val row = imageTop + 2
        val imageLeft = (inkLeft - (40 * scale).toInt()).coerceAtLeast(area.left).let { start ->
            (start until area.right).firstOrNull { x -> luma(bitmap.getPixel(x, row)) < DARK }
        } ?: return null
        // Math: below the image (300 page units tall), the first long dark run is the embed's axis line.
        var mathLeft = -1; var mathY = -1
        for (y in (imageTop + (310 * scale).toInt()) until area.bottom) {
            val run = longestDarkRun(bitmap, area, y) ?: continue
            if (run.last - run.first >= 100 * scale) { mathLeft = run.first; mathY = y; break }
        }
        return Measure(scale, inkLeft + (5 * scale).toInt(), inkCenter, imageLeft, imageTop, mathLeft, mathY)
    }

    private fun longestDarkRun(bitmap: Bitmap, area: AndroidRect, y: Int): IntRange? {
        var best: IntRange? = null; var start = -1
        for (x in area.left until area.right) {
            val dark = luma(bitmap.getPixel(x, y)) < DARK
            if (dark && start < 0) start = x
            if ((!dark || x == area.right - 1) && start >= 0) {
                val end = if (dark) x else x - 1
                if (best == null || end - start > best.last - best.first) best = start..end
                start = -1
            }
        }
        return best
    }

    private fun darkFraction(bitmap: Bitmap, xs: IntRange, y: Int): Double {
        var dark = 0; var n = 0
        var x = xs.first
        while (x <= xs.last) { if (luma(bitmap.getPixel(x, y)) < DARK) dark++; n++; x += 2 }
        return if (n == 0) 0.0 else dark.toDouble() / n
    }

    private fun luma(color: Int): Int = (Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114) / 1000
    private fun screenshot(): Bitmap = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())

    private fun save(bitmap: Bitmap, file: File) {
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** What each canvas layer holds: the ink view's transform, the image/math view's, the page background's. */
    private fun dumpViews(tag: String) {
        composeRule.runOnUiThread {
            fun field(v: Any, name: String): Any? {
                var type: Class<*>? = v.javaClass
                while (type != null) {
                    runCatching { return type!!.getDeclaredField(name).apply { isAccessible = true }.get(v) }
                    type = type.superclass
                }
                return null
            }
            fun walk(v: android.view.View) {
                val name = v.javaClass.simpleName
                if (name == "CanvasDocumentContentView" || name.endsWith("HistoryCanvasView") || name.contains("Background")) {
                    Log.i(TAG, "$tag $name viewport=${field(v, "viewportTransform")} presented=${field(v, "presentedViewportTransform")} " +
                        "visibleRect=${field(v, "visibleDocumentRect")} tx=${v.translationX},${v.translationY} scale=${v.scaleX} " +
                        "bounds=${v.left},${v.top},${v.right},${v.bottom} shown=${v.isShown}")
                }
                (v as? android.view.ViewGroup)?.let { g -> for (i in 0 until g.childCount) walk(g.getChildAt(i)) }
            }
            walk(composeRule.activity.window.decorView)
        }
    }

    private companion object {
        const val TAG = "RotationE2E"
        const val INK_LEFT = 120f
        const val INK_Y = 480f
        const val DARK = 90
        /** Page units: a few screen px at any zoom the canvas opens with. */
        const val TOLERANCE_PAGE = 3f
    }
}
