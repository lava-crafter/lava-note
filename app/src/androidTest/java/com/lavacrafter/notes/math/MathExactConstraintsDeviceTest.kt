// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.MathPageScreen
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.data.math.MathCalculationStatus
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.compute.MathInputClient
import com.lavacrafter.notes.workspace.WorkspaceRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Exact constraints on the real math page with the real plugin, through real taps and settings dialogs: a point
 * on a line is projected exactly from its typed guess, follows its line when the line's defining
 * point is edited, a midpoint chain follows exactly, and a cancelled edit changes nothing.
 */
@RunWith(AndroidJUnit4::class)
class MathExactConstraintsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val out by lazy { File(context.getExternalFilesDir(null), "math-exact-constraints").apply { mkdirs() } }
    private fun label(id: Int) = context.getString(id)

    @Before fun keepTestWindowVisible() {
        instrumentation.runOnMainSync {
            if (android.os.Build.VERSION.SDK_INT >= 27) {
                compose.activity.setShowWhenLocked(true); compose.activity.setTurnScreenOn(true)
            }
            compose.activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun screenshot(name: String) {
        val image = instrumentation.uiAutomation.takeScreenshot()!!
        try { File(out, name).outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) } } finally { image.recycle() }
    }

    private fun findOverlay(view: View): MathOverlayView? = when (view) {
        is MathOverlayView -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { findOverlay(view.getChildAt(it)) }
        else -> null
    }

    /** Screen position of a content-space point of [widget], as the page currently shows it. */
    private fun screenOf(widget: MathWidget, x: Double, y: Double): Offset {
        var result = Offset.Zero
        instrumentation.runOnMainSync {
            val overlay = findOverlay(compose.activity.window.decorView)!!
            val location = IntArray(2).also(overlay::getLocationOnScreen)
            val screen = overlay.viewportTransform.documentToScreen(widget.contentToDocument(MathPoint(x, y).toOffset()))
            result = Offset(screen.x + location[0], screen.y + location[1])
        }
        return result
    }

    private fun inject(action: Int, at: Offset, downTime: Long) {
        // Explicit stylus pointer: the simple obtain() overload leaves the tool type UNKNOWN, which the page ignores.
        val properties = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { x = at.x; y = at.y; pressure = 1f; size = 1f })
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, properties, coords, 0, 0, 1f, 1f, 0, 0,
            InputDevice.SOURCE_STYLUS, 0)
        try { instrumentation.uiAutomation.injectInputEvent(event, true) } finally { event.recycle() }
    }
    private fun tap(at: Offset) {
        val down = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, at, down); SystemClock.sleep(50); inject(MotionEvent.ACTION_UP, at, down)
        compose.waitForIdle()
    }
    private fun waitEnabled(id: Int) = compose.waitUntil(20_000) {
        if (id == R.string.math_add_to_page) compose.mathAddReady()
        else runCatching { compose.onNodeWithText(label(id)).assertIsEnabled(); true }.getOrDefault(false)
    }

    @Test fun constraintsAndChainsStayExactThroughRealSettingsEdits() {
        val raws = listOf("-3", "-2", "3", "1/3", "1", "1/2", "2")
        val calculations = runBlocking { MathInputClient(context).evaluate(raws, 0) }
        val typed = raws.zip(calculations).associate { (raw, c) -> raw to MathScalarInput(raw, c.approximation!!.toDouble(), c.json().toString()) }
        fun v(raw: String) = typed.getValue(raw).projection

        val repository = NoteContentRepository(context, StrokeManager())
        val noteId = System.currentTimeMillis()
        val page = runBlocking { repository.ensureDefaultMathWorkspacePage(noteId) }!!
        fun onPage(widget: MathWidget, id: Long) = normalizeMathWorkspaceWidget(widget).copy(id = id, workspaceId = page.workspaceId,
            workspacePageId = page.workspacePageId, measurementDisplayMode = MathMeasurementDisplayMode.ALWAYS_ON)
        fun typedPoint(id: Long, name: String, x: String, y: String, widgets: List<MathWidget> = emptyList(), constraint: Long? = null) =
            onPage(buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.POINT, MathPoint(0.0, 0.0), point = MathPoint(v(x), v(y)),
                label = name, pointConstraintWidgetId = constraint, pointConstraintLineIndex = constraint?.let { 0 },
                scalarInputs = mapOf("pointX" to typed.getValue(x), "pointY" to typed.getValue(y))), widgets, solver = PureGeometryOnly).single(), id)
        // L is defined by E and F, P lies on L, M is the midpoint of A and P.
        val e = typedPoint(1, "E", "-3", "-2")
        val f = typedPoint(2, "F", "3", "-2")
        val line = onPage(buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.LINE, MathPoint(0.0, 0.0),
            selectedWidgetIds = listOf(1L, 2L), label = "L"), listOf(e, f), solver = PureGeometryOnly).single(), 3)
        val p = typedPoint(4, "P", "1/3", "1", listOf(e, f, line), constraint = 3)
        val a = typedPoint(5, "A", "1/2", "2")
        val m = onPage(buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.MIDPOINT, MathPoint(0.0, 0.0),
            guess = MathPoint(0.4, 0.0), selectedWidgetIds = listOf(5L, 4L), label = "M"), listOf(e, f, line, p, a), solver = PureGeometryOnly).single(), 6)
        runBlocking { repository.saveMathWorkspaceContent(noteId, page.workspaceId, page.workspacePageId, listOf(e, f, line, p, a, m)) }

        val store = MathPageStateStore(repository, WorkspaceRepository(Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build().workspaceDao()))
        compose.setContent { LavaNoteTheme(SettingsUiState()) {
            MathPageScreen(noteId, page.workspaceId, page.workspacePageId, repository, store, AppPreferences(context), null, {}, {}, {},
                manageWindowExperience = false)
        } }
        fun saved() = runBlocking { repository.loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId) }.associateBy { it.id }
        fun GeoObject.text(key: String) = exactValue(key)?.takeIf { it.status == MathCalculationStatus.EXACT }?.exactDisplayText()
        fun shape(id: Long) = saved().getValue(id).geoObjects.single()
        fun Map<Long, MathWidget>.text(id: Long, key: String) = getValue(id).geoObjects.single().text(key)
        fun waitFor(what: String, condition: (Map<Long, MathWidget>) -> Boolean) = try {
            compose.waitUntil(30_000) { runCatching { condition(saved()) }.getOrDefault(false) }
        } catch (e: Throwable) {
            screenshot("stuck-$what.png")
            throw AssertionError("$what: " + saved().values.joinToString { w -> "${w.id}(${w.interactionMode})=${w.geoObjects.single().let { s -> s.exactCoordinateKeys().associateWith { s.text(it) ?: s.exactFieldValue(it) } }}" }, e)
        }
        fun pointOf(id: Long) = shape(id) as GeoObject.Point
        fun screenOfPoint(id: Long) = pointOf(id).let { screenOf(saved().getValue(id), it.x, it.y) }
        /** A real tap on a point opens its settings (points are not dragged on the math page). */
        fun editPoint(id: Long, x: String? = null, y: String? = null, confirm: Boolean = true, hint: Boolean = false, shows: String? = null) {
            val at = screenOfPoint(id)
            tap(at)
            try {
                compose.waitUntil(10_000) { compose.onAllNodesWithText(label(R.string.math_confirm_changes)).fetchSemanticsNodes().isNotEmpty() }
            } catch (e: Throwable) { screenshot("stuck-tap-$id.png"); throw AssertionError("settings of $id did not open after a tap at $at", e) }
            if (hint) compose.onNodeWithText(label(R.string.math_point_constrained_hint)).assertExists()
            shows?.let { compose.onNodeWithText(it).assertExists() }
            x?.let { compose.onNodeWithText(label(R.string.math_x)).performTextReplacement(it) }
            y?.let { compose.onNodeWithText(label(R.string.math_y)).performTextReplacement(it) }
            waitEnabled(R.string.math_confirm_changes)
            screenshot("settings-$id-${if (confirm) "confirm" else "cancel"}.png")
            compose.onNodeWithText(label(if (confirm) R.string.math_confirm_changes else R.string.math_cancel)).performScrollTo().performClick()
            compose.waitForIdle()
        }

        // Created exactly: P is projected onto L, M is the midpoint of A and P.
        waitFor("initial") { now -> now.text(4, "x") == "1/3" && now.text(6, "x") == "5/12" }
        assertEquals("-2", shape(4).text("y")); assertEquals("0", shape(6).text("y"))
        screenshot("1-initial.png")

        // A's settings: M follows exactly.
        editPoint(5, x = "1/6")
        waitFor("a-settings") { now -> now.text(5, "x") == "1/6" && now.text(6, "x") == "1/4" }

        // P's settings show its typed guess (1/3, 1) and the projection hint; the new guess is projected.
        editPoint(4, x = "1/2", y = "3", hint = true, shows = "1/3")
        waitFor("p-settings") { now -> now.text(4, "x") == "1/2" && now.text(6, "x") == "1/3" }
        assertEquals("-2", shape(4).text("y")); assertEquals("0", shape(6).text("y"))
        assertEquals(3.0, saved().getValue(4).dependency!!.pointY!!, 0.0)
        screenshot("2-p-edited.png")

        // A cancelled edit of A leaves every value as it was.
        val aBefore = pointOf(5)
        editPoint(5, x = "1/5", confirm = false)
        Thread.sleep(1_500)
        assertEquals(aBefore.x, pointOf(5).x, 0.0); assertEquals(aBefore.y, pointOf(5).y, 0.0)
        assertEquals("1/6", shape(5).text("x"))
        assertEquals("1/3", shape(6).text("x"))

        // F's settings: L is rebuilt through (-3,-2) and (3,1), P is projected from its guess (1/2, 3)
        // onto it, and M follows: P = (9/5, 2/5), M = (59/60, 6/5), all exact.
        editPoint(2, y = "1")
        waitFor("f-settings") { now ->
            now.text(4, "x") == "9/5" && now.text(4, "y") == "2/5" && now.text(6, "x") == "59/60" && now.text(6, "y") == "6/5"
        }
        val l = shape(3) as GeoObject.LineSegment
        assertEquals(MathLine(MathPoint(l.startX, l.startY), MathPoint(l.endX, l.endY)), pointOf(4).constraintLineOrNull())
        assertEquals("1", shape(3).text("endY"))
        compose.waitForIdle(); Thread.sleep(500)
        screenshot("3-f-edited.png")
    }
}
