// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.content.Intent
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.data.AppPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A few strokes, far fewer than start a compaction, are on the note's cover once it is left or the app is stopped. */
@LargeTest
class MainActivityCoverRefreshE2eTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val fixture = DeviceTestFixture()

    @Test
    fun theCoverShowsWhatWasWrittenAfterLeavingTheNoteAndAfterStoppingTheApp() {
        val preferences = AppPreferences(fixture.context)
        val stylusOnly = runBlocking { preferences.isStylusOnly.first() }
        runBlocking { preferences.setStylusOnly(true) }
        try {
            fixture.reset(TestRun.runId, TEST_ID)
            val noteId = fixture.seedNote(TestRun.runId, TEST_ID, "Cover")
            val intent = Intent(fixture.context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                open(scenario, noteId)
                write(scenario, noteId, strokes = 2, below = 0f)
                assertEquals("nothing is drawn while the note is open", 0, inkOnCover(noteId))
                leave(scenario)
                val afterLeaving = awaitMoreInk(noteId, than = 0, "leaving the note")

                open(scenario, noteId)
                write(scenario, noteId, strokes = 2, below = 160f)
                scenario.moveToState(Lifecycle.State.CREATED)
                awaitMoreInk(noteId, than = afterLeaving, "stopping the app")
            }
        } finally {
            runBlocking { preferences.setStylusOnly(stylusOnly) }
        }
    }

    private fun open(scenario: ActivityScenario<MainActivity>, noteId: Long) {
        val target = await("the note's card") { centerOf(scenario, "library-entry:note:$noteId") }
        val down = SystemClock.uptimeMillis()
        send(down, MotionEvent.ACTION_DOWN, target, MotionEvent.TOOL_TYPE_FINGER)
        SystemClock.sleep(50L)
        send(down, MotionEvent.ACTION_UP, target, MotionEvent.TOOL_TYPE_FINGER)
        SystemClock.sleep(4_000L)
    }

    private fun write(scenario: ActivityScenario<MainActivity>, noteId: Long, strokes: Int, below: Float) {
        val before = fixture.strokeCount(noteId)
        var center = Offset.Zero
        scenario.onActivity { activity ->
            val root = activity.window.decorView
            val at = IntArray(2).also(root::getLocationOnScreen)
            center = Offset(at[0] + root.width / 2f, at[1] + root.height / 2f)
        }
        repeat(strokes) { stroke ->
            val from = center + Offset(-150f, below + stroke * 40f)
            val down = SystemClock.uptimeMillis()
            send(down, MotionEvent.ACTION_DOWN, from, MotionEvent.TOOL_TYPE_STYLUS)
            for (step in 1..30) {
                SystemClock.sleep(8L)
                send(down, MotionEvent.ACTION_MOVE, from + Offset(step * 10f, 0f), MotionEvent.TOOL_TYPE_STYLUS)
            }
            send(down, MotionEvent.ACTION_UP, from + Offset(300f, 0f), MotionEvent.TOOL_TYPE_STYLUS)
            SystemClock.sleep(300L)
        }
        await("the strokes to be saved") { (fixture.strokeCount(noteId) == before + strokes).takeIf { it } }
    }

    private fun leave(scenario: ActivityScenario<MainActivity>) {
        repeat(3) {
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            SystemClock.sleep(1_000L)
            if (centerOf(scenario, AutomationTags.homeRoot) != null) return
        }
        throw AssertionError("home is not on screen")
    }

    private fun awaitMoreInk(noteId: Long, than: Int, after: String): Int {
        val started = SystemClock.uptimeMillis()
        val ink = await("the cover to change after $after") { inkOnCover(noteId).takeIf { it > than } }
        Log.i(TAG, "after $after: $ink dark pixels, was $than, ${SystemClock.uptimeMillis() - started} ms")
        return ink
    }

    /** The dark pixels of the preview that the library shows. */
    private fun inkOnCover(noteId: Long): Int {
        val path = runBlocking { fixture.database.noteDao().getNoteById(noteId) }?.previewPath ?: return 0
        val bitmap = BitmapFactory.decodeFile(path) ?: return 0
        val pixels = IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
        return pixels.count { color -> android.graphics.Color.alpha(color) > 128 && android.graphics.Color.luminance(color) < 0.2f }
    }

    private fun <T : Any> await(what: String, read: () -> T?): T {
        val deadline = SystemClock.uptimeMillis() + 20_000L
        while (SystemClock.uptimeMillis() < deadline) {
            read()?.let { return it }
            SystemClock.sleep(200L)
        }
        throw AssertionError("Waited in vain for $what")
    }

    private fun centerOf(scenario: ActivityScenario<MainActivity>, tag: String): Offset? {
        var center: Offset? = null
        scenario.onActivity { center = centerOf(it.window.decorView, tag) }
        return center
    }

    private fun centerOf(view: View, tag: String): Offset? {
        if (view is ViewRootForTest) {
            val node = view.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
                .firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
            if (node != null) {
                val at = IntArray(2).also(view::getLocationOnScreen)
                return node.boundsInRoot.center + Offset(at[0].toFloat(), at[1].toFloat())
            }
        }
        return (view as? ViewGroup)?.let { group ->
            (0 until group.childCount).firstNotNullOfOrNull { centerOf(group.getChildAt(it), tag) }
        }
    }

    private fun send(downTime: Long, action: Int, point: Offset, tool: Int) {
        val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = tool }
        val coordinates = MotionEvent.PointerCoords().apply {
            x = point.x
            y = point.y
            pressure = if (action == MotionEvent.ACTION_UP) 0f else 0.7f
            size = 0.1f
        }
        val source = if (tool == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, arrayOf(properties),
            arrayOf(coordinates), 0, 0, 1f, 1f, 0, 0, source, 0)
        try {
            assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true))
        } finally {
            event.recycle()
        }
    }

    private companion object {
        const val TAG = "CoverRefreshE2e"
        const val TEST_ID = "COVER-REFRESH"
    }
}
