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
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.NoteLastSessionEntity
import com.lavacrafter.notes.workspace.CanvasViewportSnapshot
import com.lavacrafter.notes.workspace.PaneDocumentViewState
import com.lavacrafter.notes.workspace.WorkspaceSnapshotCodec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.FileOutputStream

/**
 * #164: moving a lasso selection must not make the rest of the page's history ink drop to a
 * lower resolution or vanish, neither when the move starts nor when the finger lifts.
 * Screenshots compare ink outside the (original + moved) selection area before and after.
 */
@LargeTest
class MainActivityLassoMoveHistoryE2eTest {
    @get:Rule
    val composeRule = createFreshMainActivityComposeRule()

    @Test
    fun denseLassoMoveKeepsRestOfHistoryInk() {
        val r = run("L164-DENSE", dense = true, pinches = 1)
        assertTrue("history ink dropped to low resolution during lasso moves: ${r.summary}", r.blurFrames == 0)
        assertTrue("ink lost outside the selection: ${r.summary}", r.worstLost < LOST_LIMIT)
    }

    @Test
    fun denseLassoMoveAtHighZoomKeepsRestOfHistoryInk() {
        val r = run("L164-DENSE-2P", dense = true, pinches = 2)
        assertTrue("history ink dropped to low resolution during lasso moves: ${r.summary}", r.blurFrames == 0)
        assertTrue("ink lost outside the selection: ${r.summary}", r.worstLost < LOST_LIMIT)
    }

    @Test
    fun denseLassoMoveOnAMultiPageNoteKeepsRestOfHistoryInk() {
        val r = run("L164-DENSE-PAGES", dense = true, pinches = 1, pages = 3)
        assertTrue("history ink dropped to low resolution during lasso moves: ${r.summary}", r.blurFrames == 0)
        assertTrue("ink lost outside the selection: ${r.summary}", r.worstLost < LOST_LIMIT)
    }

    @Test
    fun denseLassoResizeAtHighZoomKeepsRestOfHistoryInk() {
        val r = run("L164-DENSE-2P-RESIZE", dense = true, pinches = 2, resize = true)
        assertTrue("the drag did not resize the selection: ${r.summary}", r.resized)
        assertTrue("history ink dropped to low resolution during lasso resizes: ${r.summary}", r.blurFrames == 0)
        assertTrue("ink lost outside the selection: ${r.summary}", r.worstLost < LOST_LIMIT)
    }

    @Test
    fun sparseLassoMoveLeavesNoGhostAtTheOriginalPlace() {
        val r = run("L164-SPARSE", dense = false, pinches = 1)
        assertTrue("ink lost outside the selection: ${r.summary}", r.worstLost < LOST_LIMIT)
        assertTrue("ghost ink left at the original place: ${r.summary}", r.ghostDark < GHOST_LIMIT)
    }

    private data class Result(val worstLost: Int, val ghostDark: Int, val blurFrames: Int, val resized: Boolean, val summary: String)

    private fun run(testId: String, dense: Boolean, pinches: Int, pages: Int = 1, resize: Boolean = false): Result {
        val fixture = DeviceTestFixture()
        fixture.reset(TestRun.runId, testId)
        runBlocking { com.lavacrafter.notes.data.AppPreferences(fixture.context).setStylusOnly(true) }
        val noteId = if (pages > 1) fixture.seedMultiPageNote(TestRun.runId, testId, "Lasso move $testId", pages) else fixture.seedNote(TestRun.runId, testId, "Lasso move $testId")
        fixture.seedStrokes(noteId, history(dense))
        runBlocking {
            fixture.database.workspaceDao().upsertNoteLastSession(
                NoteLastSessionEntity(
                    noteId = noteId,
                    updatedAtUtcMillis = 1_700_000_000_000L,
                    stateBlob = WorkspaceSnapshotCodec.encodeTabViewState(
                        PaneDocumentViewState(branchInitialized = true, canvasViewport = CanvasViewportSnapshot(scale = 1f, originX = 0.0, originY = 0.0)),
                    ),
                ),
            )
        }
        composeRule.waitUntil(15_000L) { composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) { composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() }
        composeRule.waitForIdle()
        SystemClock.sleep(3_000L)
        val surface = composeRule.onAllNodesWithTag("canvas-surface")[0].fetchSemanticsNode().boundsInRoot
        val toolbar = composeRule.onAllNodesWithTag("canvas-toolbar")[0].fetchSemanticsNode().boundsInRoot
        val origin = IntArray(2).also { composeRule.activity.window.decorView.getLocationOnScreen(it) }
        val area = AndroidRect(
            (origin[0] + surface.left).toInt() + 20, (origin[1] + maxOf(surface.top, toolbar.bottom)).toInt() + 120,
            (origin[0] + surface.right).toInt() - 260, (origin[1] + surface.bottom).toInt() - 20,
        )
        val center = Offset(origin[0] + surface.center.x, origin[1] + surface.center.y)
        repeat(pinches) { pinchOut(center); SystemClock.sleep(1_500L) }
        SystemClock.sleep(3_000L)

        val outDir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "l164/$testId").apply { mkdirs() }
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.canvas_tool_lasso)).performClick()
        composeRule.waitForIdle()
        // Sparse: aim the lasso at the ink nearest the centre; a lasso on empty paper selects nothing and the test
        // would pass without moving anything.
        val c = Offset(area.exactCenterX(), area.exactCenterY()).let { centre ->
            if (dense) centre else nearestInk(screenshot(), area, centre) ?: centre
        }
        val half = if (dense) Offset(160f, 110f) else Offset(220f, 160f)
        val selRect = AndroidRect((c.x - half.x).toInt(), (c.y - half.y).toInt(), (c.x + half.x).toInt(), (c.y + half.y).toInt())
        stylusPath(listOf(Offset(selRect.left.toFloat(), selRect.top.toFloat()), Offset(selRect.right.toFloat(), selRect.top.toFloat()),
            Offset(selRect.right.toFloat(), selRect.bottom.toFloat()), Offset(selRect.left.toFloat(), selRect.bottom.toFloat()),
            Offset(selRect.left.toFloat(), selRect.top.toFloat())))
        SystemClock.sleep(2_500L)
        composeRule.waitForIdle()
        val before = screenshot()
        save(before, File(outDir, "00-selected.png"))

        val frame = selectionFrameOnScreen()
        // Sparse: move away from the nearer screen edge so the moved stroke stays on screen.
        val shift = when {
            dense -> Offset(60f, 40f)
            frame.exactCenterY() > area.exactCenterY() -> Offset(0f, -260f)
            else -> Offset(0f, 260f)
        }
        val moved = AndroidRect(selRect.left + shift.x.toInt(), selRect.top + shift.y.toInt(), selRect.right + shift.x.toInt(), selRect.bottom + shift.y.toInt())
        // A lasso selects whole strokes, so on the dense page the selection frame reaches well past the lasso
        // rectangle; skip the real frame at its start and end place (plus the menu above), not the lasso rectangle.
        val frameMoved = AndroidRect(frame).apply { offset(shift.x.toInt(), shift.y.toInt()) }
        val frameCentre = Offset(frame.exactCenterX(), frame.exactCenterY())
        val skip = listOf(selRect, moved, frame, frameMoved).map { AndroidRect(it.left - 90, it.top - 330, it.right + 90, it.bottom + 90) }
        // Blur probe: grey (anti-aliased) samples over the whole area outside the selection and its menu.
        // Crisp HIGH tiles have few; a low-resolution fallback tile has many more.
        val g0 = grey(before, area, skip)
        fun blurry(b: Bitmap) = grey(b, area, skip) > g0 * 2 + 500
        val cycles = if (dense) 5 else 1
        var blurStart = 0; var blurUp = 0; var blurSettled = 0; var saved = 0
        val stylus = StylusInjector()
        // Move: press the frame's centre: at high zoom the frame is a thin strip, and the lasso centre can sit on an
        // edge handle, which resizes instead of moving.
        // Resize: drag the BOTTOM_RIGHT handle (a resize at 2x zoom left a blurry history row at the screen bottom in the
        // 2026-12-01 window); the frame size is checked after the first cycle.
        var cur = if (resize) handleOnScreen(com.lavacrafter.notes.SelectionHandle.BOTTOM_RIGHT) else frameCentre
        var resized = false
        var downAt = 0L; var upAt = 0L
        // The trace holds at most 20 s and 128 events, so it restarts for each cycle and for the final settle;
        // a frame that kept no current HIGH tile at all is a whole-page eviction.
        var evictions = 0
        fun traceSegment(label: String) {
            dumpTrace("$testId/$label", noteId, downAt)
            evictions += wholePageEvictions(noteId)
        }
        repeat(cycles) { k ->
            com.lavacrafter.notes.ink.history.HistoryRenderDebugDiagnostics.startShortTraceForNote(noteId, 20_000L)
            val target = cur + shift * (if (k % 2 == 0) 1f else -1f)
            if (k == 0) downAt = SystemClock.uptimeMillis()
            stylus.send(MotionEvent.ACTION_DOWN, cur)
            SystemClock.sleep(60L)
            stylus.send(MotionEvent.ACTION_MOVE, cur + (target - cur) * 0.1f)
            stylus.send(MotionEvent.ACTION_MOVE, cur + (target - cur) * 0.2f)
            repeat(6) { i ->
                SystemClock.sleep(30L)
                val s = screenshot()
                if (dense && blurry(s)) { blurStart++; if (saved++ < 6) save(s, File(outDir, "10-c$k-start$i-blur.png")) }
                s.recycle()
            }
            for (i in 3..10) { stylus.send(MotionEvent.ACTION_MOVE, cur + (target - cur) * (i / 10f)); SystemClock.sleep(16L) }
            SystemClock.sleep(100L)
            if (k == 0) upAt = SystemClock.uptimeMillis()
            Log.i(TAG, "$testId marks cycle=$k up=${SystemClock.uptimeMillis() - downAt}")
            stylus.send(MotionEvent.ACTION_UP, target)
            // Let Compose run what the commit started (the page demand re-reads the saved page) as the app would;
            // without this the test clock holds those effects until the final waitForIdle (#164, 2026-12-01).
            composeRule.waitForIdle()
            repeat(8) { i ->
                SystemClock.sleep(60L)
                val s = screenshot()
                if (dense && blurry(s)) { blurUp++; if (saved++ < 6) save(s, File(outDir, "30-c$k-up$i-blur.png")) }
                s.recycle()
            }
            SystemClock.sleep(2_500L)
            val st = screenshot()
            if (dense && blurry(st)) { blurSettled++; if (saved++ < 6) save(st, File(outDir, "40-c$k-settled-blur.png")) }
            else if (resize) save(st, File(outDir, "40-c$k-settled-grey${grey(st, area, skip)}.png"))
            st.recycle()
            if (resize && k == 0) {
                val now = selectionFrameOnScreen()
                resized = kotlin.math.abs(now.width() - frame.width()) > 20 || kotlin.math.abs(now.height() - frame.height()) > 20
                Log.i(TAG, "$testId resize frame ${frame.toShortString()} -> ${now.toShortString()}")
            }
            traceSegment("c$k")
            cur = target
        }
        com.lavacrafter.notes.ink.history.HistoryRenderDebugDiagnostics.startShortTraceForNote(noteId, 20_000L)
        composeRule.waitForIdle()
        val after = screenshot()
        val afterLost = lost(before, after, area, skip)
        // Whole-area blur check after everything settled.
        val greyBefore = g0
        val greyAfter = grey(after, area, skip)
        if (dense && blurry(after)) { blurSettled++; save(after, File(outDir, "99-after-blur.png")) }
        Log.i(TAG, "$testId marks after=${SystemClock.uptimeMillis() - downAt} lastUp=${upAt - downAt}")
        // Is a blurry final frame transient? Look again later.
        val greyLater = listOf(1_500L, 3_500L).map { wait ->
            SystemClock.sleep(wait)
            val later = screenshot()
            val g = grey(later, area, skip)
            Log.i(TAG, "$testId marks later=${SystemClock.uptimeMillis() - downAt} grey=$g")
            if (g > greyBefore * 2 + 500) {
                if (dense) blurSettled++
                save(later, File(outDir, "98-later-${SystemClock.uptimeMillis() - downAt}-grey$g.png"))
            }
            later.recycle()
            g
        }
        traceSegment("final")
        if (dense) blurSettled += evictions
        save(after, File(outDir, "99-after-lost$afterLost.png"))
        val lostSteps = listOf(afterLost)
        // Ghost: the original place must be paper once the selection has left (sparse page only).
        val ghost = if (dense) 0 else darkIn(after, AndroidRect(selRect.left + 40, selRect.top + 40, selRect.right - 40, selRect.bottom - 40),
            AndroidRect(moved.left - 90, moved.top - 90, moved.right + 90, moved.bottom + 90))
        val summary = "frame=${frame.toShortString()} resized=$resized pinches=$pinches blurStart=$blurStart blurUp=$blurUp blurSettled=$blurSettled g0=$g0 afterLost=$afterLost greyBefore=$greyBefore greyAfter=$greyAfter greyLater=$greyLater evictions=$evictions ghostDark=$ghost cycles=$cycles"
        Log.i(TAG, "$testId $summary")
        return Result(lostSteps.maxOrNull() ?: 0, ghost, blurStart + blurUp + blurSettled, resized, summary)
    }

    private fun dumpTrace(testId: String, noteId: Long, t0: Long) {
        com.lavacrafter.notes.ink.history.HistoryRenderDebugDiagnostics.shortTraceForNote(noteId).forEach { e ->
            val src = e.tiles.groupingBy { it.drawnSource }.eachCount()
            Log.i(TAG, "$testId trace t=${e.observedUptimeMs - t0} kind=${e.kind} motion=${e.motion} scene=${e.sceneGeneration} tiles=${e.tiles.size} " +
                "cur=${e.tiles.count { it.inCurrent }} fb=${e.tiles.count { it.inFallback }} cache=${e.tiles.count { it.cachePresent }} src=$src " +
                "rev=${e.tiles.map { it.contentIdentity.contentRevision }.distinct()}")
        }
    }

    /**
     * Frames in the current trace that kept no current HIGH tile at all: a whole-page eviction, however fast it
     * healed (screenshots can miss it; a re-read page that swapped every stroke did this, 2026-12-01).
     */
    private fun wholePageEvictions(noteId: Long): Int =
        com.lavacrafter.notes.ink.history.HistoryRenderDebugDiagnostics.shortTraceForNote(noteId).count { e ->
            e.kind == "FRAME_CHANGE" && e.tiles.isNotEmpty() &&
                e.tiles.none { it.inCurrent || it.drawnSource.toString().contains("HIGH") }
        }

    /** A selection handle's screen point. */
    private fun handleOnScreen(handle: com.lavacrafter.notes.SelectionHandle): Offset {
        var point: Offset? = null
        composeRule.runOnUiThread {
            val view = findSelectionOverlay(composeRule.activity.window.decorView) ?: return@runOnUiThread
            val p = view.selectionHandleScreenPoint(handle) ?: return@runOnUiThread
            val at = IntArray(2).also(view::getLocationOnScreen)
            point = Offset(at[0] + p.x, at[1] + p.y)
        }
        return requireNotNull(point) { "no $handle handle on the selection frame" }
    }

    /** The selection frame's screen rectangle, from the overlay view's TOP_LEFT and BOTTOM_RIGHT handles. */
    private fun selectionFrameOnScreen(): AndroidRect {
        var rect: AndroidRect? = null
        composeRule.runOnUiThread {
            val view = findSelectionOverlay(composeRule.activity.window.decorView) ?: return@runOnUiThread
            val topLeft = view.selectionHandleScreenPoint(com.lavacrafter.notes.SelectionHandle.TOP_LEFT) ?: return@runOnUiThread
            val bottomRight = view.selectionHandleScreenPoint(com.lavacrafter.notes.SelectionHandle.BOTTOM_RIGHT) ?: return@runOnUiThread
            val at = IntArray(2).also(view::getLocationOnScreen)
            rect = AndroidRect(
                at[0] + minOf(topLeft.x, bottomRight.x).toInt(), at[1] + minOf(topLeft.y, bottomRight.y).toInt(),
                at[0] + maxOf(topLeft.x, bottomRight.x).toInt(), at[1] + maxOf(topLeft.y, bottomRight.y).toInt(),
            )
        }
        return requireNotNull(rect) { "no selection frame after the lasso" }
    }

    private fun findSelectionOverlay(root: android.view.View): com.lavacrafter.notes.SelectionOverlayView? = when (root) {
        is com.lavacrafter.notes.SelectionOverlayView -> root
        is android.view.ViewGroup -> (0 until root.childCount).firstNotNullOfOrNull { findSelectionOverlay(root.getChildAt(it)) }
        else -> null
    }

    private fun lost(before: Bitmap, now: Bitmap, area: AndroidRect, skip: List<AndroidRect>): Int {
        var n = 0
        var y = area.top
        while (y < area.bottom) {
            var x = area.left
            while (x < area.right) {
                if (skip.none { it.contains(x, y) } && luma(before.getPixel(x, y)) < DARK && luma(now.getPixel(x, y)) > LIGHT) n++
                x += 2
            }
            y += 2
        }
        return n
    }

    private fun grey(bitmap: Bitmap, rect: AndroidRect, skip: List<AndroidRect> = emptyList()): Int {
        var n = 0
        var y = rect.top
        while (y < rect.bottom) {
            var x = rect.left
            while (x < rect.right) {
                if (skip.none { it.contains(x, y) }) { val l = luma(bitmap.getPixel(x, y)); if (l in 60..190) n++ }
                x += 2
            }
            y += 2
        }
        return n
    }

    private fun nearestInk(bitmap: Bitmap, area: AndroidRect, centre: Offset): Offset? {
        var best: Offset? = null
        var bestDistance = Float.MAX_VALUE
        var y = area.top
        while (y < area.bottom) {
            var x = area.left
            while (x < area.right) {
                if (luma(bitmap.getPixel(x, y)) < DARK) {
                    val d = (x - centre.x) * (x - centre.x) + (y - centre.y) * (y - centre.y)
                    if (d < bestDistance) { bestDistance = d; best = Offset(x.toFloat(), y.toFloat()) }
                }
                x += 4
            }
            y += 4
        }
        bitmap.recycle()
        return best
    }

    private fun darkIn(bitmap: Bitmap, rect: AndroidRect, exclude: AndroidRect): Int {
        var n = 0
        var y = rect.top
        while (y < rect.bottom) {
            var x = rect.left
            while (x < rect.right) {
                if (!exclude.contains(x, y) && luma(bitmap.getPixel(x, y)) < DARK) n++
                x += 2
            }
            y += 2
        }
        return n
    }

    /** Dense: zig-zag rows like the history visibility test. Sparse: a few separated short strokes. */
    private fun history(dense: Boolean): List<List<Offset>> = buildList {
        if (dense) {
            var y = 200f
            while (y < 1_000f) {
                var x = 200f
                while (x < 1_100f) { add((0..8).map { s -> Offset(x + s * 9f, y + if (s % 2 == 0) 0f else 10f) }); x += 95f }
                y += 22f
            }
        } else {
            for (row in 0 until 3) for (col in 0 until 3) {
                val x = 300f + col * 300f; val y = 400f + row * 300f
                add((0..20).map { s -> Offset(x + s * 8f, y + if (s % 2 == 0) 0f else 12f) })
            }
        }
    }

    private fun luma(color: Int): Int = (Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114) / 1000
    private fun screenshot(): Bitmap = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
    private fun save(bitmap: Bitmap, file: File) {
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        // Survives the uninstall that Gradle does after the run; pull from /sdcard/Pictures/l164.
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, file.parentFile!!.name + "_" + file.name)
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/l164")
        }
        resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)?.let { uri ->
            resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun inject(event: MotionEvent) {
        try { assertTrue(InstrumentationRegistry.getInstrumentation().uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
    }

    private fun stylusPath(points: List<Offset>) {
        val downTime = SystemClock.uptimeMillis()
        points.forEachIndexed { i, p ->
            SystemClock.sleep(16L)
            val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; points.lastIndex -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }
            val coords = MotionEvent.PointerCoords().apply { x = p.x; y = p.y; pressure = if (action == MotionEvent.ACTION_UP) 0f else 0.7f; size = 0.1f }
            inject(MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0))
        }
    }

    /** One stylus pointer; each ACTION_DOWN starts a new gesture with its own down time. */
    private class StylusInjector {
        private var downTime = 0L
        fun send(action: Int, p: Offset) {
            if (action == MotionEvent.ACTION_DOWN) downTime = SystemClock.uptimeMillis()
            val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }
            val coords = MotionEvent.PointerCoords().apply { x = p.x; y = p.y; pressure = if (action == MotionEvent.ACTION_UP) 0f else 0.7f; size = 0.1f }
            val e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
            try { assertTrue(InstrumentationRegistry.getInstrumentation().uiAutomation.injectInputEvent(e, true)) } finally { e.recycle() }
        }
    }

    private fun pinchOut(center: Offset) {
        val downTime = SystemClock.uptimeMillis()
        fun send(action: Int, half: Float, count: Int) {
            SystemClock.sleep(16L)
            val props = Array(count) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val coords = Array(count) { i -> MotionEvent.PointerCoords().apply { x = center.x + if (i == 0) -half else half; y = center.y; pressure = 0.7f; size = 0.1f } }
            inject(MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, count, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0))
        }
        send(MotionEvent.ACTION_DOWN, 100f, 1)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 100f, 2)
        for (step in 1..14) send(MotionEvent.ACTION_MOVE, 100f + step * 30f, 2)
        send(MotionEvent.ACTION_MOVE, 520f, 2)
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 520f, 2)
        send(MotionEvent.ACTION_UP, 520f, 1)
        composeRule.waitForIdle()
    }

    private companion object {
        const val TAG = "L164E2E"
        const val DARK = 90
        const val LIGHT = 200
        const val LOST_LIMIT = 200
        const val GHOST_LIMIT = 60
    }
}
