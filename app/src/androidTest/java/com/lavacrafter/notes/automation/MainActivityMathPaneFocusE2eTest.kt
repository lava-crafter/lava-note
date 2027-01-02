// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.canvas.input.AccidentalTouchConfiguration
import com.lavacrafter.notes.workspace.PaneId
import com.lavacrafter.notes.workspace.ROOT_PANE_ID
import com.lavacrafter.notes.workspace.SplitDirection
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** A canvas beside a math page: a touch on either takes the focus, and a stroke that does so is kept. */
@LargeTest
class MainActivityMathPaneFocusE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-pane-focus")

    @Test fun aTouchOnTheMathPageFocusesItsPane(): Unit = with(driver) {
        val fixture = DeviceTestFixture()
        val testId = "MATH-PANE-FOCUS-01"
        fixture.reset(TestRun.runId, testId)
        val canvasNote = fixture.seedNote(TestRun.runId, testId, "Canvas")
        val mathNote = fixture.seedNote(TestRun.runId, testId, "Math")
        openNote(canvasNote)
        val workspace = compose.runOnIdle {
            ViewModelProvider(compose.activity, (compose.activity.application as LavaNoteApplication).appContainer.viewModelFactory)[WorkspaceViewModel::class.java]
        }
        val mathPane = requireNotNull(runBlocking { workspace.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Right, mathNote) })
        fun center(pane: PaneId) = compose.onNodeWithTag(AutomationTags.workspacePane(pane.value)).fetchSemanticsNode().boundsInRoot.center
        fun waitFocus(pane: PaneId) = compose.waitUntil(15_000) { workspace.state.value.focusedPaneId == pane }
        waitCanvas()
        openMathWorkspaceFromCanvasMenu()
        waitText(R.string.math_toolbar_point)

        for ((strokes, toolType) in listOf(1 to MotionEvent.TOOL_TYPE_FINGER, 2 to MotionEvent.TOOL_TYPE_STYLUS)) {
            val start = center(ROOT_PANE_ID) + Offset(-80f, strokes * 60f)
            drag(listOf(start, start + Offset(160f, 40f)))
            waitFocus(ROOT_PANE_ID)
            compose.waitUntil(15_000) { fixture.strokeCount(canvasNote) == strokes }
            screenshot("$strokes-canvas-focused.png")
            tap(center(mathPane) + Offset(150f, 200f), toolType)
            waitFocus(mathPane)
            screenshot("$strokes-math-focused.png")
        }
    }

    @Test fun aRestingHandLeavesTheFocusAndALassoTakesItBack(): Unit = with(driver) {
        val fixture = DeviceTestFixture()
        val testId = "MATH-PANE-FOCUS-02"
        fixture.reset(TestRun.runId, testId)
        val canvasNote = fixture.seedNote(TestRun.runId, testId, "Canvas")
        val mathNote = fixture.seedNote(TestRun.runId, testId, "Math")
        openNote(canvasNote)
        val workspace = compose.runOnIdle {
            ViewModelProvider(compose.activity, (compose.activity.application as LavaNoteApplication).appContainer.viewModelFactory)[WorkspaceViewModel::class.java]
        }
        val mathPane = requireNotNull(runBlocking { workspace.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Right, mathNote) })
        fun center(pane: PaneId) = compose.onNodeWithTag(AutomationTags.workspacePane(pane.value)).fetchSemanticsNode().boundsInRoot.center
        fun waitFocus(pane: PaneId) = compose.waitUntil(15_000) { workspace.state.value.focusedPaneId == pane }
        fun staysFocused(message: String, pane: PaneId) {
            SystemClock.sleep(700)
            assertEquals(message, pane, workspace.state.value.focusedPaneId)
        }
        fun tabBar(): Rect {
            SystemClock.sleep(700)
            compose.waitForIdle()
            return compose.onNodeWithTag(AutomationTags.workspaceActionCollapseTabs).fetchSemanticsNode().boundsInRoot
        }
        waitCanvas()
        openMathWorkspaceFromCanvasMenu()
        val onCanvas = center(ROOT_PANE_ID)
        val onMath = center(mathPane) + Offset(150f, 200f)

        drag(listOf(onCanvas, onCanvas + Offset(160f, 40f)))
        waitFocus(ROOT_PANE_ID)
        compose.waitUntil(15_000) { fixture.strokeCount(canvasNote) == 1 }
        val besideCanvas = tabBar()
        // Contact sizes tell a palm only on a device and system version they were measured on.
        if (AccidentalTouchConfiguration.forCurrentDevice().shapeHeuristicsEnabled) {
            tapWithPalm(onMath)
            staysFocused("a palm-sized contact", ROOT_PANE_ID)
        }
        drawWithHandOn(onCanvas + Offset(0f, 100f), onCanvas + Offset(160f, 140f), hand = onMath)
        staysFocused("a hand while the pen writes", ROOT_PANE_ID)
        compose.waitUntil(15_000) { fixture.strokeCount(canvasNote) == 2 }

        hover(onCanvas)
        try {
            tap(onMath, MotionEvent.TOOL_TYPE_FINGER)
        } finally {
            // Left hovering, the pen would make the system refuse the next test's.
            hoverExit(onCanvas)
        }
        staysFocused("a finger while the pen hovers", ROOT_PANE_ID)

        tap(onMath, MotionEvent.TOOL_TYPE_FINGER)
        waitFocus(mathPane)
        screenshot("5-math-focused.png")
        assertEquals("the tab bar moved with the focus", besideCanvas, tabBar())

        tap(onCanvas + Offset(0f, 200f))
        waitFocus(ROOT_PANE_ID)
        tapToolbarAction(AutomationTags.canvasActionLasso)
        tap(onMath, MotionEvent.TOOL_TYPE_FINGER)
        waitFocus(mathPane)
        val strokes = fixture.strokeCount(canvasNote)
        val corner = onCanvas + Offset(-60f, -60f)
        drag(listOf(corner, corner + Offset(280f, 0f), corner + Offset(280f, 160f), corner + Offset(0f, 160f), corner))
        waitFocus(ROOT_PANE_ID)
        screenshot("6-lasso-focused-canvas.png")
        assertEquals("the lasso wrote a stroke", strokes, fixture.strokeCount(canvasNote))
    }

    @Test fun theHandOfThePenTakesNoFocusAndTheSidebarStaysClosed(): Unit = with(driver) {
        val fixture = DeviceTestFixture()
        val testId = "MATH-PANE-FOCUS-03"
        fixture.reset(TestRun.runId, testId)
        val canvasNote = fixture.seedNote(TestRun.runId, testId, "Canvas")
        val mathNote = fixture.seedNote(TestRun.runId, testId, "Math")
        openNote(canvasNote)
        val workspace = compose.runOnIdle {
            ViewModelProvider(compose.activity, (compose.activity.application as LavaNoteApplication).appContainer.viewModelFactory)[WorkspaceViewModel::class.java]
        }
        val mathPane = requireNotNull(runBlocking { workspace.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Right, mathNote) })
        fun center(pane: PaneId) = compose.onNodeWithTag(AutomationTags.workspacePane(pane.value)).fetchSemanticsNode().boundsInRoot.center
        fun waitFocus(pane: PaneId) = compose.waitUntil(15_000) { workspace.state.value.focusedPaneId == pane }
        fun staysFocused(message: String, pane: PaneId) {
            SystemClock.sleep(700)
            assertEquals(message, pane, workspace.state.value.focusedPaneId)
        }
        fun sidebars() = compose.onAllNodesWithTag(AutomationTags.canvasSidebar).fetchSemanticsNodes().size
        waitCanvas()
        openMathWorkspaceFromCanvasMenu()
        waitText(R.string.math_toolbar_point)
        val onCanvas = center(ROOT_PANE_ID)
        val onMath = center(mathPane) + Offset(150f, 200f)

        tap(onCanvas)
        waitFocus(ROOT_PANE_ID)
        // More of the hand comes down after the system ended the hover, soon and late.
        for (apartMs in listOf(8L, 300L)) {
            hover(onCanvas)
            try {
                restHand(onMath, onMath + Offset(0f, 90f), apartMs)
            } finally {
                hoverExit(onCanvas)
            }
            staysFocused("a second finger after $apartMs ms", ROOT_PANE_ID)
        }

        tap(onMath, MotionEvent.TOOL_TYPE_FINGER)
        waitFocus(mathPane)
        hover(onMath)
        try {
            tap(onCanvas, MotionEvent.TOOL_TYPE_FINGER)
        } finally {
            hoverExit(onMath)
        }
        staysFocused("a hand on the canvas while the pen is on the math page", mathPane)
        tap(onCanvas, MotionEvent.TOOL_TYPE_FINGER)
        waitFocus(ROOT_PANE_ID)

        compose.onNodeWithTag(AutomationTags.canvasActionToggleSidebar).performClick()
        compose.waitUntil(5_000) { sidebars() == 1 }
        tap(onMath, MotionEvent.TOOL_TYPE_FINGER)
        waitFocus(mathPane)
        compose.waitUntil(5_000) { sidebars() == 0 }
        // Not by a touch on the canvas, which closes the sidebar itself.
        compose.runOnIdle { workspace.focusPane(ROOT_PANE_ID) }
        waitFocus(ROOT_PANE_ID)
        SystemClock.sleep(700)
        assertEquals("the sidebar came back", 0, sidebars())
    }
}
