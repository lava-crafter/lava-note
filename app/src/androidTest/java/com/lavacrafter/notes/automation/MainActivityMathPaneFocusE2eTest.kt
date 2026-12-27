// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.ViewModelProvider
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.workspace.PaneId
import com.lavacrafter.notes.workspace.ROOT_PANE_ID
import com.lavacrafter.notes.workspace.SplitDirection
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import kotlinx.coroutines.runBlocking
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
}
