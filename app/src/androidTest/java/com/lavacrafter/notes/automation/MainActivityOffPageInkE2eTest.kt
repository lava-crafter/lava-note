// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.Bitmap
import android.graphics.Color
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
 * Phase 10 off-page ink (record §9): the ink layer is clipped to the stroke's page when the stroke starts
 * (InkStrokeInputHandler), so the part of a stroke past the page edge must never be shown. A stroke crosses the
 * page's right edge; screenshots while the pen is down, right after pen-up, after the hand-off, and while the next
 * stroke is down count ink pixels outside the page.
 */
@LargeTest
class MainActivityOffPageInkE2eTest {
    @get:Rule
    val composeRule = createFreshMainActivityComposeRule()

    private var originalStylusOnly: Boolean? = null

    @After
    fun restoreStylusOnlyPreference() {
        originalStylusOnly?.let { original -> runBlocking { AppPreferences(composeRule.activity).setStylusOnly(original) } }
    }

    @Test
    fun inkPastThePageEdgeIsNeverShown() {
        val fixture = DeviceTestFixture()
        fixture.reset(TestRun.runId, "P10-OFF-PAGE-INK")
        val preferences = AppPreferences(fixture.context)
        originalStylusOnly = runBlocking { preferences.isStylusOnly.first() }
        runBlocking { preferences.setStylusOnly(true) }
        val noteId = fixture.seedMultiPageNote(TestRun.runId, "P10-OFF-PAGE-INK", "Off-page ink", pageCount = 1)
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        SystemClock.sleep(2_000L)
        val outDir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "p10-offpage")
            .apply { mkdirs() }
        val surface = composeRule.onAllNodesWithTag("canvas-surface")[0].fetchSemanticsNode().boundsInRoot
        val origin = IntArray(2).also { composeRule.activity.window.decorView.getLocationOnScreen(it) }
        val center = Offset(origin[0] + surface.center.x, origin[1] + surface.center.y)

        var shot = screenshot()
        var edge = pageRightEdge(shot, center)
        // The page must leave room on its right: zoom out until it does.
        var pinches = 0
        while ((edge == null || edge > shot.width - 260) && pinches < 3) {
            injectPinch(center, fromHalf = 420f, toHalf = 220f)
            SystemClock.sleep(1_500L)
            shot = screenshot()
            edge = pageRightEdge(shot, center)
            pinches++
        }
        save(shot, File(outDir, "00-before.png"))
        val pageRight = checkNotNull(edge) { "page right edge not found on row ${center.y}" }
        Log.i(TAG, "pageRight=$pageRight width=${shot.width} pinches=$pinches row=${center.y}")
        assertTrue("room right of the page: edge=$pageRight width=${shot.width}", pageRight < shot.width - 200)

        val y = center.y
        val offBand = android.graphics.Rect(pageRight + 6, (y - 30).toInt(), minOf(pageRight + 150, shot.width - 2), (y + 30).toInt())
        val onBand = android.graphics.Rect(pageRight - 280, (y - 30).toInt(), pageRight - 6, (y + 30).toInt())
        val beforeOff = dark(shot, offBand)

        val counts = linkedMapOf<String, Pair<Int, Int>>()
        fun capture(label: String) {
            val bitmap = screenshot()
            Log.i(TAG, "$label inkLayer=${inkLayerState()}")
            counts[label] = dark(bitmap, onBand) to (dark(bitmap, offBand) - beforeOff)
            save(bitmap, File(outDir, "${counts.size}-$label.png"))
        }

        // Stroke 1: from inside the page to 120 px past its right edge.
        val first = Stylus()
        val start = Offset(pageRight - 260f, y)
        first.send(MotionEvent.ACTION_DOWN, start)
        (1..24).forEach { step -> first.send(MotionEvent.ACTION_MOVE, start + Offset(step * 16f, 0f)) }
        capture("pen-down")
        first.send(MotionEvent.ACTION_UP, start + Offset(24 * 16f, 0f))
        capture("after-up")
        SystemClock.sleep(1_500L)
        composeRule.waitForIdle()
        capture("settled")

        // Stroke 2, inside the page and away from stroke 1: the moment stroke 1's hand-off has to be complete.
        val second = Stylus()
        val start2 = Offset(pageRight - 260f, y + 160f)
        second.send(MotionEvent.ACTION_DOWN, start2)
        (1..6).forEach { step -> second.send(MotionEvent.ACTION_MOVE, start2 + Offset(step * 16f, 10f)) }
        capture("next-pen-down")
        second.send(MotionEvent.ACTION_UP, start2 + Offset(6 * 16f, 10f))
        SystemClock.sleep(1_500L)
        composeRule.waitForIdle()
        capture("final")

        val summary = counts.entries.joinToString { (label, c) -> "$label: onPage=${c.first} offPage=${c.second}" }
        Log.i(TAG, "pageRight=$pageRight offBand=$offBand $summary")
        assertTrue("stroke drawn on the page: $summary", counts.getValue("settled").first > 50)
        assertTrue("ink shown past the page edge: $summary", counts.values.all { it.second <= OFF_PAGE_TOLERANCE })
    }

    /** Where the in-progress ink view is on screen, and the clip and mask it currently has. */
    private fun inkLayerState(): String {
        var result = "not found"
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val found = mutableListOf<androidx.ink.authoring.InProgressStrokesView>()
            fun collect(view: android.view.View) {
                if (view is androidx.ink.authoring.InProgressStrokesView) found += view
                if (view is android.view.ViewGroup) (0 until view.childCount).forEach { collect(view.getChildAt(it)) }
            }
            collect(composeRule.activity.window.decorView)
            result = found.joinToString(" | ") { ink ->
                val location = IntArray(2).also(ink::getLocationOnScreen)
                val mask = ink.maskPath?.let { path -> android.graphics.RectF().also { path.computeBounds(it, true) } }
                val host = ink.parent as? android.view.View
                "${System.identityHashCode(ink)} screen=(${location[0]},${location[1]}) size=${ink.width}x${ink.height} " +
                    "vis=${ink.visibility} hostAlpha=${host?.alpha} clip=${ink.clipBounds} maskBounds=$mask"
            }.ifEmpty { "none" }
        }
        return result
    }

    /** First x right of [center] where the page colour (sampled at the centre) ends, or null at the screen edge. */
    private fun pageRightEdge(bitmap: Bitmap, center: Offset): Int? {
        val y = center.y.toInt()
        val page = bitmap.getPixel(center.x.toInt(), y)
        var run = 0
        for (x in center.x.toInt() until bitmap.width) {
            val c = bitmap.getPixel(x, y)
            val diff = kotlin.math.abs(Color.red(c) - Color.red(page)) + kotlin.math.abs(Color.green(c) - Color.green(page)) +
                kotlin.math.abs(Color.blue(c) - Color.blue(page))
            if (diff > 24) {
                run++
                if (run >= 6) return x - run + 1
            } else run = 0
        }
        return null
    }

    private fun dark(bitmap: Bitmap, rect: android.graphics.Rect): Int {
        var n = 0
        for (y in rect.top until rect.bottom) for (x in rect.left until rect.right) {
            val c = bitmap.getPixel(x, y)
            if ((Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000 < 90) n++
        }
        return n
    }

    private fun injectPinch(center: Offset, fromHalf: Float, toHalf: Float) {
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, half: Float, count: Int) {
            SystemClock.sleep(12L)
            val properties = Array(count) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val coords = Array(count) { i ->
                MotionEvent.PointerCoords().apply { x = center.x + if (i == 0) -half else half; y = center.y; pressure = 1f; size = 1f }
            }
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, count, properties, coords, 0, 0, 1f, 1f, 0, 0,
                InputDevice.SOURCE_TOUCHSCREEN, 0)
            try {
                InstrumentationRegistry.getInstrumentation().uiAutomation.injectInputEvent(event, true)
            } finally {
                event.recycle()
            }
        }
        send(MotionEvent.ACTION_DOWN, fromHalf, 1)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), fromHalf, 2)
        (1..12).forEach { step -> send(MotionEvent.ACTION_MOVE, fromHalf + (toHalf - fromHalf) * step / 12f, 2) }
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), toHalf, 2)
        send(MotionEvent.ACTION_UP, toHalf, 1)
    }

    private fun screenshot(): Bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())

    private fun save(bitmap: Bitmap, file: File) {
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private class Stylus {
        private val downTime = SystemClock.uptimeMillis()

        fun send(action: Int, point: Offset) {
            SystemClock.sleep(8L)
            val properties = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
            val coords = arrayOf(MotionEvent.PointerCoords().apply {
                x = point.x; y = point.y; pressure = if (action == MotionEvent.ACTION_UP) 0f else 0.7f; size = 0.1f
            })
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, properties, coords, 0, 0, 1f, 1f, 0, 0,
                InputDevice.SOURCE_STYLUS, 0)
            try {
                assertTrue(InstrumentationRegistry.getInstrumentation().uiAutomation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
    }

    private companion object {
        const val TAG = "P10OffPageInkE2E"
        const val OFF_PAGE_TOLERANCE = 40
    }
}
