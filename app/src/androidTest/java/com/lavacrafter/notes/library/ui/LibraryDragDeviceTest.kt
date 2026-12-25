// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.DeviceTestFixture
import com.lavacrafter.notes.automation.TestRun
import com.lavacrafter.notes.data.FolderEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Drags notes and folders on home in the real app. The touches come through the system, as those of a finger or a pen do. */
class LibraryDragDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val fixture = DeviceTestFixture()
    private val dao get() = fixture.database.noteDao()
    private val uiAutomation get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    /** With 840dp the tree stays beside the content, so that a drag can go from one to the other. */
    @Before
    fun theTreeIsBesideTheContent() {
        val width = compose.activity.resources.configuration.screenWidthDp
        assumeTrue("The window is ${width}dp wide", width >= 840)
    }

    @Test
    fun aFingerDragsANoteIntoTheTreeAndUndoBringsItBack() = noteIntoTheTreeAndBack(MotionEvent.TOOL_TYPE_FINGER)

    @Test
    fun aPenDragsANoteIntoTheTreeAndUndoBringsItBack() = noteIntoTheTreeAndBack(MotionEvent.TOOL_TYPE_STYLUS)

    private fun noteIntoTheTreeAndBack(tool: Int) {
        reset("LIBRARY-DRAG-NOTE-$tool")
        val folder = seedFolder("Physics")
        val note = fixture.seedNote(TestRun.runId, "LIBRARY-DRAG-NOTE-$tool", "Waves")
        waitFor("library-entry:note:$note")
        waitFor(AutomationTags.folderItem(folder))

        drag("library-entry:note:$note", tool) { moveTo(center(AutomationTags.folderItem(folder))) }

        compose.waitUntil(10_000) { folderOf(note) == folder }
        val undo = compose.activity.getString(R.string.home_undo)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(undo).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(undo).performClick()
        compose.waitUntil(10_000) { folderOf(note) == null }
    }

    @Test
    fun aFolderTileGoesIntoAFolderOfTheTreeButNotIntoItself() {
        reset("LIBRARY-DRAG-FOLDER")
        val moved = seedFolder("Waves")
        val target = seedFolder("Physics")
        waitFor("library-entry:folder:$moved")
        waitFor(AutomationTags.folderItem(target))

        drag("library-entry:folder:$moved") { moveTo(center(AutomationTags.folderItem(moved))) }
        compose.waitForIdle()
        assertEquals(null, parentOf(moved))

        drag("library-entry:folder:$moved") { moveTo(center(AutomationTags.folderItem(target))) }
        compose.waitUntil(10_000) { parentOf(moved) == target }
    }

    @Test
    fun aNoteDroppedOnTrashIsDeleted() {
        reset("LIBRARY-DRAG-TRASH")
        val note = fixture.seedNote(TestRun.runId, "LIBRARY-DRAG-TRASH", "Waves")
        waitFor("library-entry:note:$note")
        waitFor("home-scope-trash")

        drag("library-entry:note:$note") { moveTo(center("home-scope-trash")) }

        compose.waitUntil(10_000) { runBlocking { dao.getNoteById(note) }?.deletedAt != null }
    }

    @Test
    fun holdingAtTheLowerEdgeScrollsTheTreeToAFolderBelow() {
        reset("LIBRARY-DRAG-SCROLL")
        val folders = List(40) { seedFolder("Folder %02d".format(it)) }
        val note = fixture.seedNote(TestRun.runId, "LIBRARY-DRAG-SCROLL", "Waves")
        // From inside one of the folders, whose content is only the note.
        runBlocking { dao.updateNote(requireNotNull(dao.getNoteById(note)).copy(folderId = folders.first())) }
        waitFor(AutomationTags.folderItem(folders.first()))
        compose.onNodeWithTag(AutomationTags.folderItem(folders.first())).performClick()
        waitFor("library-entry:note:$note")
        val last = AutomationTags.folderItem(folders.last())
        assertTrue("the last folder starts out of sight", !inSight(last))

        drag("library-entry:note:$note") {
            val pane = compose.onNodeWithTag("home-folder-pane").fetchSemanticsNode()
            val x = center(AutomationTags.folderItem(folders.first())).x
            // Above the Trash row, if that stays below the tree.
            val bottom = minOf(pane.positionOnScreen.y + pane.size.height, topOf("home-scope-trash") ?: Float.MAX_VALUE)
            moveTo(Offset(x, bottom - 12f * compose.activity.resources.displayMetrics.density))
            hold(15_000) { inSight(last) }
            Log.i("LibraryDrag", "last folder at ${center(last)}, finger at $at")
            moveTo(center(last))
            hold(400) { false }
            moveTo(center(last))
        }

        compose.waitUntil(10_000) { folderOf(note) != folders.first() }
        assertEquals(folders.last(), folderOf(note))
    }

    @Test
    fun aLongPressThatDoesNotMoveOpensTheMenu() {
        reset("LIBRARY-DRAG-MENU")
        val folder = seedFolder("Physics")
        val note = fixture.seedNote(TestRun.runId, "LIBRARY-DRAG-MENU", "Waves")
        waitFor("library-entry:note:$note")
        waitFor(AutomationTags.folderItem(folder))

        press(center("library-entry:note:$note"), MotionEvent.TOOL_TYPE_FINGER) { hold(300) { false } }

        compose.waitUntil(5_000) { compose.onAllNodesWithTag("lava-menu-header", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(null, folderOf(note))
    }

    private fun reset(testId: String) = fixture.reset(TestRun.runId, testId)

    private fun seedFolder(name: String): Long = runBlocking { dao.insertFolder(FolderEntity(name = name)) }

    private fun folderOf(note: Long): Long? = runBlocking { requireNotNull(dao.getNoteById(note)).folderId }

    private fun parentOf(folder: Long): Long? = runBlocking { requireNotNull(dao.getFolderById(folder)).parentId }

    private fun waitFor(tag: String) = compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

    private fun topOf(tag: String): Float? = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().firstOrNull()?.positionOnScreen?.y

    private fun center(tag: String): Offset = compose.onNodeWithTag(tag).fetchSemanticsNode().run {
        positionOnScreen + Offset(size.width / 2f, size.height / 2f)
    }

    /** All of it, and not only an edge. */
    private fun inSight(tag: String): Boolean = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().firstOrNull()
        ?.let { it.size.height > 0 && it.boundsInRoot.height >= it.size.height - 1f } == true

    private fun drag(from: String, tool: Int = MotionEvent.TOOL_TYPE_FINGER, path: Touch.() -> Unit) = press(center(from), tool) {
        moveTo(at + Offset(0f, 3f * ViewConfiguration.get(compose.activity).scaledTouchSlop))
        compose.waitUntil(3_000) { compose.onAllNodesWithTag("library-drag").fetchSemanticsNodes().isNotEmpty() }
        path()
    }

    /** Holds [start] for the time of a long press, does [path], and lets go where that ends. */
    private fun press(start: Offset, tool: Int, path: Touch.() -> Unit) {
        val touch = Touch(start, tool)
        touch.send(MotionEvent.ACTION_DOWN)
        var ended = false
        try {
            touch.hold(ViewConfiguration.getLongPressTimeout() + 250L) { false }
            touch.path()
            touch.send(MotionEvent.ACTION_UP)
            ended = true
        } finally {
            // The next test must not start with this finger still down.
            if (!ended) touch.send(MotionEvent.ACTION_CANCEL)
        }
    }

    private inner class Touch(var at: Offset, private val tool: Int) {
        private val downTime = SystemClock.uptimeMillis()

        fun moveTo(end: Offset) {
            val start = at
            repeat(MOVES) { step ->
                at = start + (end - start) * ((step + 1f) / MOVES)
                send(MotionEvent.ACTION_MOVE)
                frame()
            }
        }

        fun hold(millis: Long, until: () -> Boolean) {
            val end = SystemClock.uptimeMillis() + millis
            while (SystemClock.uptimeMillis() < end && !until()) frame()
        }

        /** The time of the app is that of the test rule, which stands still unless it is told to go on. */
        private fun frame() {
            SystemClock.sleep(16)
            compose.mainClock.advanceTimeByFrame()
        }

        fun send(action: Int) {
            val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = tool }
            val coordinates = MotionEvent.PointerCoords().apply {
                x = at.x
                y = at.y
                pressure = if (action == MotionEvent.ACTION_UP) 0f else 0.7f
                size = 0.1f
            }
            val source = if (tool == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN
            val event = MotionEvent.obtain(
                downTime, SystemClock.uptimeMillis(), action, 1, arrayOf(properties), arrayOf(coordinates), 0, 0, 1f, 1f, 0, 0, source, 0,
            )
            try {
                assertTrue(uiAutomation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
    }

    private companion object {
        const val MOVES = 20
    }
}
