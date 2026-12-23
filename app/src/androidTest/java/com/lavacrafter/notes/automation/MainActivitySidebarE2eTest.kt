// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * The editor sidebar in the real app, without a scrim: a stroke on the page beside it is drawn and
 * closes it, back closes only the sidebar, choosing a page keeps it open and choosing a note closes
 * it. Pen touches are injected through the window manager, the way a real pen arrives.
 */
@LargeTest
class MainActivitySidebarE2eTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @org.junit.Before fun prepareRequestedOrientation() {
        com.lavacrafter.notes.prepareUiPhase2Orientation()
        composeRule.waitForIdle()
        com.lavacrafter.notes.assertUiPhase2Orientation()
    }

    @org.junit.After fun verifyRequestedOrientation() {
        com.lavacrafter.notes.assertUiPhase2Orientation()
    }

    private val fixture = DeviceTestFixture()

    @Test
    fun aStrokeBesideTheOpenSidebarIsDrawnAndClosesIt() {
        val noteId = seed("SIDEBAR-STROKE-01") { fixture.seedNote(TestRun.runId, it, "Sidebar stroke note") }
        val surface = openNote(noteId)
        openSidebar()

        strokeAbove(surface)

        // A touch on the page removes the sidebar in the frame the stroke starts.
        assertSidebarGone()
        composeRule.waitUntil(15_000L) { runCatching { fixture.strokeCount(noteId) }.getOrDefault(0) == 1 }
        assertEquals(1, fixture.strokeCount(noteId))
    }

    @Test
    fun inANarrowWindowTheSheetOpensAtHalfHeightAndAStrokeAboveItClosesIt() {
        val noteId = seed("SIDEBAR-SHEET-01") { fixture.seedNote(TestRun.runId, it, "Sidebar sheet note") }
        val surface = openNote(noteId)
        val window = composeRule.onAllNodesWithTag(AutomationTags.workspaceRoot)[0].fetchSemanticsNode().boundsInRoot
        val density = composeRule.activity.resources.displayMetrics.density
        assumeTrue("Only below 600dp", window.width / density < 600f)
        openSidebar()

        composeRule.onNodeWithTag(AutomationTags.canvasSidebarHandle).fetchSemanticsNode()
        val sheet = composeRule.onNodeWithTag(AutomationTags.canvasSidebar).fetchSemanticsNode().boundsInRoot
        // Half the page tall: the upper half of the page stays clear.
        assertTrue("sheet top ${sheet.top} below page middle ${surface.center.y}", sheet.top >= surface.center.y - 2 * density)

        strokeAbove(surface)

        assertSidebarGone()
        composeRule.waitUntil(15_000L) { runCatching { fixture.strokeCount(noteId) }.getOrDefault(0) == 1 }
    }

    @Test
    fun backClosesOnlyTheSidebar() {
        val noteId = seed("SIDEBAR-BACK-01") { fixture.seedNote(TestRun.runId, it, "Sidebar back note") }
        openNote(noteId)
        openSidebar()

        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()

        composeRule.waitUntil(5_000L) { !sidebarShown() }
        composeRule.waitForIdle()
        // Still in the note, and back went no further than the sidebar.
        assertTrue(composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText(text(R.string.workspace_back_again_to_close)).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText(text(R.string.workspace_back_again_to_continue)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun choosingAPageKeepsTheSidebarOpenAndChoosingANoteClosesIt() {
        val testId = "SIDEBAR-CHOOSE-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedMultiPageNote(TestRun.runId, testId, "Sidebar pages note", pageCount = 12)
        // A4 pages: without a page size the whole note can fit the screen and the first page stays current.
        kotlinx.coroutines.runBlocking {
            val dao = fixture.database.noteDao()
            dao.updateNote(requireNotNull(dao.getNoteById(noteId)).copy(canvasWidth = 794f, canvasHeight = 1123f, canvasPageHeight = 1123f))
        }
        val otherId = fixture.seedNote(TestRun.runId, testId, "Sidebar other note")
        // A middle page: the canvas can bring it to the top, so it becomes the current page. The
        // last pages cannot get there and the page above them stays the current one.
        val target = fixture.pageIds(noteId)[6]
        openNote(noteId)
        openSidebar()

        // Pages is the default tab.
        composeRule.onNodeWithTag("pages-list").performScrollToNode(hasTestTag("page-thumbnail:$target"))
        composeRule.onNodeWithTag("page-thumbnail:$target").performClick()
        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodes(hasTestTag("page-thumbnail:$target") and isSelected()).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        assertTrue("the sidebar stays open after choosing a page", sidebarShown())

        composeRule.onNodeWithText(text(R.string.canvas_sidebar_notes)).performClick()
        composeRule.onNodeWithTag("note-browser-search").performTextInput("Sidebar other note")
        composeRule.onNodeWithTag("note-browser-search").performImeAction()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("note-browser-search:$otherId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("note-browser-search:$otherId").performScrollTo().performClick()
        composeRule.waitUntil(5_000L) { !sidebarShown() }

        // Open again: the Notes tab is kept and marks the note now open, in the search results
        // when the search is still there.
        openSidebar()
        composeRule.waitUntil(15_000L) {
            listOf("tree", "recent", "search").any { section ->
                composeRule.onAllNodes(hasTestTag("note-browser-$section:$otherId") and isSelected()).fetchSemanticsNodes().isNotEmpty()
            }
        }
    }

    @Test
    fun renamingFromTheSidebarShowsTheNewNameAndSavesIt() {
        val noteId = seed("SIDEBAR-RENAME-01") { fixture.seedNote(TestRun.runId, it, "Sidebar old name") }
        openNote(noteId)
        composeRule.openNoteMenu()
        composeRule.onNodeWithTag("lava-menu-item:rename").performClick()
        val field = hasSetTextAction() and hasText("Sidebar old name")
        composeRule.waitUntil(5_000L) { composeRule.onAllNodes(field).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNode(field).performTextReplacement("Sidebar new name")
        composeRule.onNodeWithText(text(R.string.home_rename)).performClick()

        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodes(hasTestTag(AutomationTags.canvasSidebarNoteTitle) and hasText("Sidebar new name"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue("the sidebar stays open", sidebarShown())
        val saved = kotlinx.coroutines.runBlocking { fixture.database.noteDao().getNoteById(noteId) }
        assertEquals("Sidebar new name", saved?.title)
    }

    @Test
    fun theBranchMenuCreatesSwitchesRenamesAndDeletes() {
        val noteId = seed("SIDEBAR-BRANCH-01") { fixture.seedMultiPageNote(TestRun.runId, it, "Sidebar branch note", pageCount = 3) }
        openNote(noteId)
        openSidebar()
        waitForPages(3)

        chooseInBranchMenu("new-branch")
        composeRule.onNodeWithText(text(R.string.home_create)).performClick()
        waitForPages(1)

        chooseInBranchMenu("branch-$DEFAULT_NOTE_BRANCH_ID")
        waitForPages(3)
        val created = branches(noteId).single { it.branchId != DEFAULT_NOTE_BRANCH_ID }
        chooseInBranchMenu("branch-${created.branchId}")
        waitForPages(1)

        chooseInBranchMenu("rename-branch")
        composeRule.onNode(hasSetTextAction()).performTextReplacement("Draft")
        composeRule.onNodeWithText(text(R.string.home_rename)).performClick()
        waitForBranch("Draft")
        assertEquals("Draft", branches(noteId).single { it.branchId == created.branchId }.displayName)

        chooseInBranchMenu("delete-branch")
        composeRule.onNodeWithText(text(R.string.canvas_delete)).performClick()
        waitForPages(3)
        assertEquals(listOf(DEFAULT_NOTE_BRANCH_ID), branches(noteId).map { it.branchId })
        assertTrue("the sidebar stays open", sidebarShown())
    }

    private fun chooseInBranchMenu(id: String) {
        // Items are off while the action before is still running.
        composeRule.waitUntil(15_000L) {
            if (composeRule.onAllNodesWithTag("lava-menu-item:$id").fetchSemanticsNodes().isEmpty()) {
                composeRule.onNodeWithTag(AutomationTags.canvasSidebarShowBranches).performClick()
                composeRule.waitForIdle()
            }
            composeRule.onAllNodes(hasTestTag("lava-menu-item:$id") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lava-menu-item:$id").performClick()
        composeRule.waitForIdle()
    }

    private fun waitForPages(count: Int) = composeRule.waitUntil(15_000L) {
        composeRule.onAllNodesWithText("1 / $count").fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForBranch(name: String) {
        val description = composeRule.activity.getString(R.string.canvas_sidebar_branch_row, name)
        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun branches(noteId: Long) = kotlinx.coroutines.runBlocking {
        com.lavacrafter.notes.data.NoteContentRepository(composeRule.activity, com.lavacrafter.notes.manager.StrokeManager()).loadNoteBranches(noteId)
    }

    private fun seed(testId: String, note: (String) -> Long): Long {
        fixture.reset(TestRun.runId, testId)
        return note(testId)
    }

    private fun openNote(noteId: Long): Rect {
        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(text(R.string.canvas_note_loading)).fetchSemanticsNodes().isEmpty()
        }
        return composeRule.onAllNodesWithTag("canvas-surface")[0].fetchSemanticsNode().boundsInRoot
    }

    private fun openSidebar() {
        composeRule.onNodeWithContentDescription(text(R.string.canvas_toggle_sidebar)).performClick()
        composeRule.waitUntil(5_000L) { sidebarShown() }
        composeRule.waitForIdle()
    }

    private fun sidebarShown(): Boolean =
        composeRule.onAllNodesWithTag(AutomationTags.canvasSidebar).fetchSemanticsNodes().isNotEmpty()

    private fun assertSidebarGone() {
        composeRule.waitForIdle()
        assertTrue("the sidebar closed with the touch on the page", !sidebarShown())
    }

    /**
     * A short stroke in the middle of the page, a quarter down: clear of the side card, which is
     * 320dp at the start, and above the half-height sheet.
     */
    private fun strokeAbove(surface: Rect) {
        val y = surface.top + surface.height * 0.25f
        injectStylusPath(
            listOf(
                screenPoint(Offset(surface.left + surface.width * 0.45f, y)),
                screenPoint(Offset(surface.left + surface.width * 0.52f, y + 10f)),
                screenPoint(Offset(surface.left + surface.width * 0.58f, y)),
            ),
        )
    }

    private fun injectStylusPath(points: List<Offset>) {
        require(points.size >= 2)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val downTime = SystemClock.uptimeMillis()
        points.forEachIndexed { index, point ->
            val action = when (index) {
                0 -> MotionEvent.ACTION_DOWN
                points.lastIndex -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val event = stylusEvent(downTime, downTime + index * 16L, action, point)
            try {
                assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
    }

    private fun stylusEvent(downTime: Long, eventTime: Long, action: Int, point: Offset): MotionEvent {
        val properties = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_STYLUS
        }
        val coordinates = MotionEvent.PointerCoords().apply {
            x = point.x
            y = point.y
            pressure = if (action == MotionEvent.ACTION_UP) 0f else 0.7f
            size = 0.1f
        }
        return MotionEvent.obtain(
            downTime, eventTime, action, 1, arrayOf(properties), arrayOf(coordinates),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0,
        )
    }

    private fun screenPoint(pointInRoot: Offset): Offset {
        val location = IntArray(2)
        composeRule.activity.window.decorView.getLocationOnScreen(location)
        return Offset(location[0] + pointInRoot.x, location[1] + pointInRoot.y)
    }

    private fun text(resourceId: Int): String = composeRule.activity.getString(resourceId)
}
