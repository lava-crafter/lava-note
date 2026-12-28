// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.Bitmap
import com.lavacrafter.notes.math.mathAddReady
import android.graphics.RectF
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.printToString
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SelectionHandle
import com.lavacrafter.notes.SelectionOverlayView
import com.lavacrafter.notes.canvas.scene.CanvasDocumentContentView
import com.lavacrafter.notes.math.MathOverlayView
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.contentToDocument
import kotlinx.coroutines.flow.first
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import java.io.File

/**
 * Real input for the math production-entry tests on MainActivity: stylus and finger events injected
 * through the system, taps at a node's on-screen position, and text committed through the focused
 * view's input connection the way a soft keyboard commits it.
 *
 * Also a rule, ordered inside the compose rule (`@get:Rule(order = 1)`), so it runs while the
 * activity is still up: it keeps the screen on, and on a failure saves a screenshot, the semantics
 * trees and the stack trace to `files/e2e/<outDirName>/`, which `scripts/device-test.sh` pulls.
 */
class MathE2eDriver(
    private val compose: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
    outDirName: String,
) : TestWatcher() {
    private companion object {
        /** A fingertip's contact size. One of 0.8 or more is taken for a palm. */
        const val FINGER_SIZE = 0.1f
    }

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val context get() = instrumentation.targetContext
    val out by lazy { File(context.getExternalFilesDir(null), "e2e/$outDirName").apply { mkdirs() } }
    fun label(id: Int) = context.getString(id)
    val composeRule get() = compose

    override fun starting(description: Description) = keepScreenOn()

    override fun failed(e: Throwable, description: Description) {
        val name = "failure-${description.methodName}"
        runCatching { File(out, "$name.txt").writeText(e.stackTraceToString()) }
        runCatching {
            val image = instrumentation.uiAutomation.takeScreenshot() ?: return@runCatching
            try { File(out, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) } } finally { image.recycle() }
        }
        runCatching {
            val roots = compose.onAllNodes(isRoot(), useUnmergedTree = true)
            val count = roots.fetchSemanticsNodes().size
            File(out, "$name-semantics.txt").writeText((0 until count).joinToString("\n\n") { roots[it].printToString(Int.MAX_VALUE) })
        }
    }

    private fun keepScreenOn() = instrumentation.runOnMainSync {
        compose.activity.setShowWhenLocked(true); compose.activity.setTurnScreenOn(true)
        compose.activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    fun screenBitmap(): Bitmap = instrumentation.uiAutomation.takeScreenshot()!!

    fun screenshot(name: String) {
        compose.waitForIdle()
        val image = instrumentation.uiAutomation.takeScreenshot() ?: return
        try { File(out, name).outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) } } finally { image.recycle() }
    }

    private fun inject(action: Int, at: Offset, downTime: Long, toolType: Int, size: Float = if (toolType == MotionEvent.TOOL_TYPE_FINGER) FINGER_SIZE else 1f) {
        val properties = arrayOf(MotionEvent.PointerProperties().apply { id = 0; this.toolType = toolType })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { x = at.x; y = at.y; pressure = 1f; this.size = size })
        val source = if (toolType == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, properties, coords, 0, 0, 1f, 1f, 0, 0, source, 0)
        try { instrumentation.uiAutomation.injectInputEvent(event, true) } finally { event.recycle() }
    }

    fun tap(at: Offset, toolType: Int = MotionEvent.TOOL_TYPE_STYLUS) {
        val down = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, at, down, toolType); SystemClock.sleep(50); inject(MotionEvent.ACTION_UP, at, down, toolType)
        compose.waitForIdle()
    }

    /** A contact as large as a resting hand. */
    fun tapWithPalm(at: Offset) {
        val down = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, at, down, MotionEvent.TOOL_TYPE_FINGER, size = 1f)
        SystemClock.sleep(50)
        inject(MotionEvent.ACTION_UP, at, down, MotionEvent.TOOL_TYPE_FINGER, size = 1f)
        compose.waitForIdle()
    }

    /** A pen stroke during which a finger or hand comes down at [hand] and lifts again. */
    /** Two contacts of one hand, [apartMs] apart. */
    fun restHand(first: Offset, second: Offset, apartMs: Long) {
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, count: Int) {
            val places = listOf(first, second).take(count)
            val properties = Array(count) { index -> MotionEvent.PointerProperties().apply { id = index; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val coords = Array(count) { index -> MotionEvent.PointerCoords().apply { x = places[index].x; y = places[index].y; pressure = 1f; size = FINGER_SIZE } }
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, count, properties, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { check(instrumentation.uiAutomation.injectInputEvent(event, true)) { "refused: $event" } } finally { event.recycle() }
        }
        val secondIndex = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        send(MotionEvent.ACTION_DOWN, 1)
        SystemClock.sleep(apartMs)
        send(MotionEvent.ACTION_POINTER_DOWN or secondIndex, 2)
        SystemClock.sleep(50)
        send(MotionEvent.ACTION_POINTER_UP or secondIndex, 2)
        send(MotionEvent.ACTION_UP, 1)
        compose.waitForIdle()
    }
    fun drawWithHandOn(from: Offset, to: Offset, hand: Offset) {
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, pen: Offset, withHand: Boolean) {
            val places = if (withHand) listOf(pen, hand) else listOf(pen)
            val properties = Array(places.size) { index -> MotionEvent.PointerProperties().apply { id = index; toolType = if (index == 0) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER } }
            val coords = Array(places.size) { index -> MotionEvent.PointerCoords().apply { x = places[index].x; y = places[index].y; pressure = 1f; size = FINGER_SIZE } }
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, places.size, properties, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { check(instrumentation.uiAutomation.injectInputEvent(event, true)) { "refused: $event" } } finally { event.recycle() }
            SystemClock.sleep(16)
        }
        fun at(step: Int) = from + (to - from) * (step / 12f)
        val handIndex = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        send(MotionEvent.ACTION_DOWN, from, withHand = false)
        for (step in 1..4) send(MotionEvent.ACTION_MOVE, at(step), withHand = false)
        send(MotionEvent.ACTION_POINTER_DOWN or handIndex, at(4), withHand = true)
        for (step in 5..8) send(MotionEvent.ACTION_MOVE, at(step), withHand = true)
        send(MotionEvent.ACTION_POINTER_UP or handIndex, at(8), withHand = true)
        for (step in 9..12) send(MotionEvent.ACTION_MOVE, at(step), withHand = false)
        send(MotionEvent.ACTION_UP, to, withHand = false)
        compose.waitForIdle()
    }

    /** A press held for [millis] without moving (long press). */
    fun hold(at: Offset, millis: Long, toolType: Int = MotionEvent.TOOL_TYPE_FINGER) {
        val down = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, at, down, toolType); SystemClock.sleep(millis); inject(MotionEvent.ACTION_UP, at, down, toolType)
        compose.waitForIdle()
    }

    /** A stylus (or finger) path through [points], sampled like a real stroke. */
    fun drag(points: List<Offset>, toolType: Int = MotionEvent.TOOL_TYPE_STYLUS) {
        require(points.size >= 2)
        val down = SystemClock.uptimeMillis()
        val sampled = buildList {
            add(points.first())
            points.zipWithNext().forEach { (a, b) -> for (step in 1..8) add(a + (b - a) * (step / 8f)) }
        }
        sampled.forEachIndexed { index, point ->
            val action = when (index) { 0 -> MotionEvent.ACTION_DOWN; sampled.lastIndex -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            inject(action, point, down, toolType)
            SystemClock.sleep(12)
        }
        compose.waitForIdle()
    }

    /**
     * Taps once the node has stopped moving (bars slide while the keyboard closes). A node under
     * the keyboard is reached the way a user reaches it: the keyboard is closed first.
     */
    fun tapNode(node: SemanticsNodeInteraction) {
        if (underKeyboard(node.fetchSemanticsNode())) hideKeyboard()
        var last = node.fetchSemanticsNode().layoutInfo.coordinates.positionOnScreen()
        repeat(20) {
            SystemClock.sleep(150)
            compose.waitForIdle()
            val now = node.fetchSemanticsNode().layoutInfo.coordinates.positionOnScreen()
            if (now == last) return tapSemantics(node.fetchSemanticsNode())
            last = now
        }
        tapSemantics(node.fetchSemanticsNode())
    }

    /** Screen coordinates, so nodes in popups (menus) are hit in their own window. */
    fun tapSemantics(node: SemanticsNode) {
        val coordinates = node.layoutInfo.coordinates
        val topLeft = coordinates.positionOnScreen()
        tap(Offset(topLeft.x + coordinates.size.width / 2f, topLeft.y + coordinates.size.height / 2f), MotionEvent.TOOL_TYPE_FINGER)
    }

    fun clickText(id: Int) = tapNode(compose.onNodeWithText(label(id)).scrolledIntoView())

    /**
     * Taps a button while the keyboard stays shown, as a user would; fails when the keyboard covers
     * the button even after its panel is scrolled.
     */
    fun clickTextWithKeyboardShown(id: Int) {
        check(imeVisible() || keypadVisible()) { "the keyboard is not shown" }
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (true) {
            val node = compose.onNodeWithText(label(id)).scrolledIntoView()
            compose.waitForIdle()
            if (!underKeyboard(node.fetchSemanticsNode())) break
            if (SystemClock.uptimeMillis() > deadline) {
                val (top, center) = keyboardTopAndCenter(node.fetchSemanticsNode())
                throw AssertionError("${label(id)} is under the keyboard: centre y=$center, keyboard top=$top")
            }
            SystemClock.sleep(150)
        }
        check(imeVisible() || keypadVisible()) { "the keyboard closed before the tap" }
        tapNode(compose.onNodeWithText(label(id)))
    }

    /** Scrolls a node into view when it sits in a scrollable container (menus and bars may not). */
    private fun SemanticsNodeInteraction.scrolledIntoView(): SemanticsNodeInteraction =
        runCatching { performScrollTo() }.getOrDefault(this)

    /** Focuses a field with a real tap, then replaces its text through the input connection. */
    fun type(field: Int, text: String) = type(label(field), text)

    /** [type] for a field whose label is formatted text (e.g. a curve range's "t to"). */
    fun type(fieldLabel: String, text: String) {
        tapNode(compose.onNodeWithText(fieldLabel).scrolledIntoView())
        compose.waitForIdle()
        // A field in a dialog has its own window: the activity's decor view holds no focus then.
        // A math field on the math page has no input connection (it is typed with the math keypad);
        // like a field in a dialog's window, its whole text is set through its semantics.
        var textInput = false
        instrumentation.runOnMainSync {
            textInput = compose.activity.window.decorView.findFocus()?.onCreateInputConnection(android.view.inputmethod.EditorInfo()) != null
        }
        if (!textInput) {
            compose.onNodeWithText(fieldLabel).performTextReplacement(text)
            compose.waitForIdle()
            compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
            return
        }
        instrumentation.runOnMainSync {
            val view = compose.activity.window.decorView.findFocus() ?: error("no focused view for ${fieldLabel}")
            val connection = view.onCreateInputConnection(android.view.inputmethod.EditorInfo()) ?: error("no input connection")
            connection.beginBatchEdit()
            connection.performContextMenuAction(android.R.id.selectAll)
            connection.commitText(text, 1)
            connection.endBatchEdit()
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    fun waitText(id: Int, timeoutMs: Long = 20_000) =
        compose.waitUntil(timeoutMs) { compose.onAllNodesWithText(label(id)).fetchSemanticsNodes().isNotEmpty() }

    /** For Add (always enabled, see mathAddReady): until it would create. */
    fun waitEnabled(id: Int) = compose.waitUntil(20_000) {
        if (id == R.string.math_add_to_page) compose.mathAddReady()
        else runCatching { compose.onNodeWithText(label(id)).assertIsEnabled(); true }.getOrDefault(false)
    }

    fun waitTagEnabled(tag: String) = compose.waitUntil(20_000) {
        runCatching { compose.onNodeWithTag(tag).assertIsEnabled(); true }.getOrDefault(false)
    }

    fun imeVisible(): Boolean {
        var visible = false
        instrumentation.runOnMainSync {
            visible = androidx.core.view.ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
        }
        return visible
    }

    /** The math keypad of a focused math field (it replaces the system keyboard on the math page). */
    fun keypadVisible() = compose.onAllNodesWithTag("math_keypad").fetchSemanticsNodes().isNotEmpty()

    fun waitKeyboardClosed() = compose.waitUntil(5_000) { !imeVisible() && !keypadVisible() }

    /** The math keypad's hide key, or system Back, which closes a shown keyboard (and only that while it is shown). */
    fun hideKeyboard() {
        if (keypadVisible()) {
            tapSemantics(compose.onNodeWithTag("math_key_hide").fetchSemanticsNode())
            compose.waitUntil(5_000) { !keypadVisible() }
        }
        if (!imeVisible()) return
        instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        waitKeyboardClosed()
    }

    private fun underKeyboard(node: SemanticsNode): Boolean = keyboardTopAndCenter(node).let { (top, center) -> center > top }

    /**
     * The keyboard's top edge on screen (MAX_VALUE when hidden), from the input method window's own
     * bounds (the activity's insets do not give screen positions in a split workspace), and the
     * node's vertical centre.
     */
    private fun keyboardTopAndCenter(node: SemanticsNode): Pair<Int, Float> {
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val keyboard = automation.windows.firstOrNull { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        val imeTop = keyboard?.let { android.graphics.Rect().also(it::getBoundsInScreen).top } ?: Int.MAX_VALUE
        val keypadTop = compose.onAllNodesWithTag("math_keypad").fetchSemanticsNodes().minOfOrNull { it.layoutInfo.coordinates.positionOnScreen().y.toInt() } ?: Int.MAX_VALUE
        val keyboardTop = minOf(imeTop, keypadTop)
        val center = node.layoutInfo.coordinates.positionOnScreen().y + node.layoutInfo.coordinates.size.height / 2f
        return keyboardTop to center
    }

    fun openNote(noteId: Long) {
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty() }
        tapNode(compose.onNodeWithTag("library-entry:note:$noteId"))
        waitCanvas()
    }

    fun waitCanvas() = compose.waitUntil(30_000) {
        compose.onAllNodesWithTag(AutomationTags.canvasSurface).fetchSemanticsNodes().isNotEmpty() &&
            compose.onAllNodesWithText(label(R.string.canvas_note_loading)).fetchSemanticsNodes().isEmpty()
    }

    /** The note menu in the sidebar, which belongs to the focused pane. */
    fun openMathWorkspaceFromCanvasMenu() {
        compose.openNoteMenu()
        clickText(R.string.canvas_menu_math_workspace)
        waitText(R.string.math_toolbar_point)
    }

    /** The menu entry for [id] (an open dropdown shows it last, above the button showing the current choice). */
    fun clickMenuItem(id: Int) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(label(id)).fetchSemanticsNodes().isNotEmpty() }
        tapSemantics(compose.onAllNodesWithText(label(id)).fetchSemanticsNodes().last())
    }

    /**
     * Puts the math-page action on the toolbar (it is not a default action), keeping the toolbar
     * narrow enough for a phone; returns the previous configuration for [restoreToolbar].
     */
    fun showMathPageOnToolbar(): com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig = kotlinx.coroutines.runBlocking {
        val preferences = com.lavacrafter.notes.data.AppPreferences(context)
        val previous = preferences.toolbarConfig.first()
        preferences.setToolbarConfig(previous.copy(schemaVersion = com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig.CURRENT_SCHEMA_VERSION,
            visibleActions = listOf("PEN", "ERASER", "LASSO", "MATH_PAGE", "UNDO", "REDO").map(com.lavacrafter.notes.ui.toolbar.ToolbarAction::valueOf)))
        previous
    }

    fun restoreToolbar(config: com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig) = kotlinx.coroutines.runBlocking {
        com.lavacrafter.notes.data.AppPreferences(context).setToolbarConfig(config)
    }

    /** The toolbar scrolls where it does not fit, so the action can be out of view. */
    fun tapToolbarAction(tag: String) = tapNode(compose.onNodeWithTag(tag).performScrollTo())

    fun undo() = tapToolbarAction(AutomationTags.canvasActionUndo)
    fun redo() = tapToolbarAction(AutomationTags.canvasActionRedo)

    /** Saved math of the note's default branch: page objects and embeds (workspace sources excluded). */
    fun savedCanvasMath(noteId: Long): List<MathWidget> = kotlinx.coroutines.runBlocking {
        com.lavacrafter.notes.data.NoteContentRepository(context, com.lavacrafter.notes.manager.StrokeManager())
            .loadMathWidgets(noteId, com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID)
    }.filter { it.storageRole == com.lavacrafter.notes.math.MathWidgetStorageRole.NOTE_PAGE || it.isEmbedWidget() }

    /** Runs a shell command as the shell user (force-stop, am start, ...). */
    fun shell(command: String): String {
        val fd = instrumentation.uiAutomation.executeShellCommand(command)
        return android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { it.readText() }
    }

    private fun <T : View> views(view: View, type: Class<T>): List<T> = when {
        type.isInstance(view) -> listOf(type.cast(view)!!)
        view is ViewGroup -> (0 until view.childCount).flatMap { views(view.getChildAt(it), type) }
        else -> emptyList()
    }

    private fun MathOverlayView.holds(widget: MathWidget) =
        mathWidgets.any { it.id == widget.id && it.workspacePageId == widget.workspacePageId }

    /**
     * The shown math page overlay. Canvases keep their own overlays (one per pane), so with a
     * [widget] the overlay holding that math page widget is chosen; ids alone can repeat across them.
     */
    private fun mathOverlay(widget: MathWidget? = null): MathOverlayView {
        val shown = views(compose.activity.window.decorView, MathOverlayView::class.java).filter { it.isShown && it.width > 0 }
        return (widget?.let { w -> shown.firstOrNull { it.holds(w) } }
            ?: shown.maxByOrNull { it.width.toLong() * it.height }) ?: error("no math overlay shown")
    }

    /** The plugin's conditions and holes for [widget]'s function on the shown math page. */
    internal fun functionAnalysis(widget: MathWidget): com.lavacrafter.notes.math.compute.MathFunctionAnalysis? {
        var result: com.lavacrafter.notes.math.compute.MathFunctionAnalysis? = null
        instrumentation.runOnMainSync {
            val overlay = mathOverlay(widget)
            // The page's own copy: a saved widget can differ in frame/transform, which keys the analysis.
            val live = overlay.mathWidgets.firstOrNull { it.id == widget.id } ?: widget
            val graph = live.geoObjects.firstNotNullOfOrNull { it as? com.lavacrafter.notes.math.GeoObject.FunctionGraph }
            result = graph?.let { overlay.preparedFunctions?.analysisFor(live, it) }
        }
        return result
    }

    /** The shown math page's widgets as the page holds them: (id, raw text of a curve or function). */
    fun mathPageWidgets(): List<Pair<Long, String?>> {
        var result = emptyList<Pair<Long, String?>>()
        instrumentation.runOnMainSync {
            result = mathOverlay().mathWidgets.map { w -> w.id to w.geoObjects.firstNotNullOfOrNull {
                (it as? com.lavacrafter.notes.math.GeoObject.Curve)?.rawInput ?: (it as? com.lavacrafter.notes.math.GeoObject.FunctionGraph)?.rawInput } }
        }
        return result
    }

    /** Widgets (ids, top first) whose prepared geometry the math page hits at a screen point, with the hit radius in screen px. */
    fun plottedHitsAt(at: Offset, radiusScreenPx: Float = 40f): List<Long> {
        var result = emptyList<Long>()
        instrumentation.runOnMainSync {
            val overlay = mathOverlay()
            val location = IntArray(2).also(overlay::getLocationOnScreen)
            val document = overlay.viewportTransform.screenToDocument(Offset(at.x - location[0], at.y - location[1]))
            val radius = radiusScreenPx / overlay.viewportTransform.safeScale
            result = overlay.mathWidgets.reversed().filter { it.hitTestGeometry(document, radius, overlay.preparedFunctions) != null }.map { it.id }
        }
        return result
    }

    /** The hole coordinates the math page previews under a hovering pen, if any. */
    /** The equation labels the shown math overlay drew last, and whether each was typeset. */
    fun equationLabels(): List<Pair<String, Boolean>> {
        var result: List<Pair<String, Boolean>> = emptyList()
        instrumentation.runOnMainSync { result = mathOverlay().drawnEquationLabels }
        return result
    }

    fun hoveredHoleText(): String? {
        var result: String? = null
        instrumentation.runOnMainSync { result = mathOverlay().hoveredHole?.second }
        return result
    }

    /** A stylus hovering (not touching) at [at]: enter, a few moves, no exit. */
    fun hover(at: Offset) {
        val down = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_HOVER_ENTER, at, down, MotionEvent.TOOL_TYPE_STYLUS)
        repeat(3) { SystemClock.sleep(30); inject(MotionEvent.ACTION_HOVER_MOVE, at + Offset(it.toFloat(), 0f), down, MotionEvent.TOOL_TYPE_STYLUS) }
        compose.waitForIdle()
    }

    fun hoverExit(at: Offset) {
        inject(MotionEvent.ACTION_HOVER_EXIT, at, SystemClock.uptimeMillis(), MotionEvent.TOOL_TYPE_STYLUS)
        compose.waitForIdle()
    }

    /** Whether a shown math page holds [widget] (the page is open in some pane). */
    fun mathPageShows(widget: MathWidget): Boolean {
        var result = false
        instrumentation.runOnMainSync {
            result = views(compose.activity.window.decorView, MathOverlayView::class.java).any { it.isShown && it.width > 0 && it.holds(widget) }
        }
        return result
    }

    /** The math page overlay's function state: stale (pending/failed), render revision, document scale. */
    fun mathFunctionState(): Triple<Boolean, Long, Float> {
        var result = Triple(false, 0L, 0f)
        instrumentation.runOnMainSync {
            val overlay = mathOverlay()
            result = Triple(overlay.functionsStale, overlay.preparedFunctions?.renderRevision ?: 0L, overlay.viewportTransform.safeScale)
        }
        return result
    }

    /** Screen position of a content-space point of [widget] on the math page. */
    fun screenOf(widget: MathWidget, x: Double, y: Double): Offset {
        var result = Offset.Zero
        instrumentation.runOnMainSync {
            val overlay = mathOverlay(widget)
            val location = IntArray(2).also(overlay::getLocationOnScreen)
            val screen = overlay.viewportTransform.documentToScreen(widget.contentToDocument(Offset(x.toFloat(), y.toFloat())))
            result = Offset(screen.x + location[0], screen.y + location[1])
        }
        return result
    }

    /** Screen position of a math-page document point (the page's own coordinates). */
    fun screenOfDocument(x: Float, y: Float): Offset {
        var result = Offset.Zero
        instrumentation.runOnMainSync {
            val overlay = mathOverlay()
            val location = IntArray(2).also(overlay::getLocationOnScreen)
            val screen = overlay.viewportTransform.documentToScreen(Offset(x, y))
            result = Offset(screen.x + location[0], screen.y + location[1])
        }
        return result
    }

    /** Shown canvas surfaces, top to bottom (one per pane showing a canvas). */
    private fun canvasViews(): List<CanvasDocumentContentView> =
        views(compose.activity.window.decorView, CanvasDocumentContentView::class.java).filter { it.isShown && it.width > 0 }
            .sortedBy { IntArray(2).also(it::getLocationOnScreen)[1] }

    /** Prepared (Core-sampled) functions handed to each shown canvas, top to bottom. */
    fun canvasPreparedFunctionCounts(): List<Int?> {
        var counts = emptyList<Int?>()
        instrumentation.runOnMainSync { counts = canvasViews().map { it.preparedFunctions?.functionCount } }
        return counts
    }

    /**
     * Dark (ink-coloured) pixels on the screen inside [left, top, right, bottom], sampled every
     * second pixel: curves and strokes count, the page grid and background do not.
     */
    fun darkPixels(left: Int, top: Int, right: Int, bottom: Int): Int {
        val screen = screenBitmap()
        try {
            var dark = 0
            for (y in top until bottom.coerceAtMost(screen.height) step 2) for (x in left until right.coerceAtMost(screen.width) step 2) {
                val p = screen.getPixel(x, y)
                if (android.graphics.Color.red(p) < 90 && android.graphics.Color.green(p) < 90 && android.graphics.Color.blue(p) < 90) dark++
            }
            return dark
        } finally { screen.recycle() }
    }

    /** The labels every shown math overlay drew in its last frame, with their boxes on screen. */
    fun drawnLabelBoxesOnScreen(): List<Pair<String, RectF>> {
        var result = emptyList<Pair<String, RectF>>()
        instrumentation.runOnMainSync {
            result = views(compose.activity.window.decorView, MathOverlayView::class.java).filter { it.isShown && it.width > 0 }.flatMap { overlay ->
                val location = IntArray(2).also(overlay::getLocationOnScreen)
                overlay.drawnLabelBoxes.map { (text, box) -> text to RectF(box).apply { offset(location[0].toFloat(), location[1].toFloat()) } }
            }
        }
        return result
    }

    fun shownCanvasCount(): Int { var n = 0; instrumentation.runOnMainSync { n = canvasViews().size }; return n }

    /** On-screen bounds of a math widget drawn on the canvas of the [pane]-th pane from the top. */
    fun canvasWidgetScreenBounds(widgetId: Long, pane: Int = 0): RectF {
        var result: RectF? = null
        instrumentation.runOnMainSync {
            val view = canvasViews().getOrNull(pane) ?: error("CanvasDocumentContentView $pane is absent")
            val local = view.mathWidgetScreenBounds(widgetId) ?: error("Math widget $widgetId is absent from the published scene")
            val location = IntArray(2).also(view::getLocationOnScreen)
            result = RectF(local).apply { offset(location[0].toFloat(), location[1].toFloat()) }
        }
        return requireNotNull(result)
    }

    fun selectionHandle(handle: SelectionHandle): Offset {
        var result: Offset? = null
        instrumentation.runOnMainSync {
            val view = views(compose.activity.window.decorView, SelectionOverlayView::class.java).firstOrNull { it.isShown }
                ?: error("SelectionOverlayView is absent")
            val local = view.selectionHandleScreenPoint(handle) ?: error("Selection handle $handle is absent")
            val location = IntArray(2).also(view::getLocationOnScreen)
            result = Offset(location[0] + local.x, location[1] + local.y)
        }
        return requireNotNull(result)
    }

    fun selectionShown(): Boolean {
        var shown = false
        instrumentation.runOnMainSync {
            shown = views(compose.activity.window.decorView, SelectionOverlayView::class.java).any { it.isShown }
        }
        return shown
    }

    /** Lasso tool, then a stylus loop around [bounds]. */
    fun lasso(bounds: RectF) {
        tapToolbarAction(AutomationTags.canvasActionLasso)
        compose.waitUntil(5_000) { selectionShown() }
        val m = 80f
        drag(listOf(Offset(bounds.left - m, bounds.top - m), Offset(bounds.right + m, bounds.top - m),
            Offset(bounds.right + m, bounds.bottom + m), Offset(bounds.left - m, bounds.bottom + m), Offset(bounds.left - m, bounds.top - m)))
        compose.waitUntil(15_000) { compose.onAllNodesWithText(label(R.string.canvas_copy)).fetchSemanticsNodes().isNotEmpty() }
    }
}
