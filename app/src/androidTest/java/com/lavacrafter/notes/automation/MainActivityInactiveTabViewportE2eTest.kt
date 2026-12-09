// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.content.ComponentCallbacks2
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.canvas.session.DocumentLoadState
import com.lavacrafter.notes.canvas.viewport.PreciseViewportPosition
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.workspace.OpenNoteResult
import com.lavacrafter.notes.workspace.WorkspaceDocumentSessionStatus
import com.lavacrafter.notes.workspace.WorkspaceTabRef
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * A tab left in the background keeps its place. Hiding the app (going home, locking the screen)
 * unloads the documents of inactive tabs under memory pressure; the tab's viewport stays, and
 * reopening the tab reads the document again. While it reads, the page layout has one page; the
 * viewport must not be fitted to it, or the tab reopens at the end of page one.
 */
@LargeTest
class MainActivityInactiveTabViewportE2eTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()
    private var originalStylusOnly: Boolean? = null

    @After
    fun restoreStylusOnlyPreference() {
        originalStylusOnly?.let { original ->
            runBlocking { AppPreferences(compose.activity).setStylusOnly(original) }
        }
    }

    @Test
    fun anInactiveTabReopensWhereItWasAfterTheAppWasHidden() {
        val fixture = DeviceTestFixture()
        val testId = "CANVAS-VIEWPORT-E2E-02"
        fixture.reset(TestRun.runId, testId)
        val preferences = AppPreferences(fixture.context)
        originalStylusOnly = runBlocking { preferences.isStylusOnly.first() }
        runBlocking { preferences.setStylusOnly(true) }
        val scrolledNoteId = fixture.seedMultiPageNote(TestRun.runId, testId, "Inactive tab viewport", pageCount = 6)
        val otherNoteId = fixture.seedNote(TestRun.runId, testId, "Inactive tab other")

        compose.waitUntil(timeoutMillis = 15_000L) {
            compose.onAllNodesWithTag("library-entry:note:$scrolledNoteId").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("library-entry:note:$scrolledNoteId").performClick()
        val workspace = compose.runOnIdle {
            ViewModelProvider(
                compose.activity,
                (compose.activity.application as LavaNoteApplication).appContainer.viewModelFactory,
            )[WorkspaceViewModel::class.java]
        }
        compose.waitUntil(timeoutMillis = 15_000L) {
            compose.runOnIdle { workspace.state.value.tabs.values.any { it.noteId == scrolledNoteId } }
        }
        val scrolledTab = compose.runOnIdle {
            val state = workspace.state.value
            val tab = state.tabs.values.single { it.noteId == scrolledNoteId }
            WorkspaceTabRef(state.workspaceId, state.focusedPaneId, tab.tabId, scrolledNoteId)
        }
        waitCanvasLoaded(workspace, scrolledTab)

        // Both tabs are open before the pan, as in use: the tab bar that a second tab shows makes the
        // canvas shorter, and a resize refits the viewport around its center.
        assertEquals(OpenNoteResult.Opened, runBlocking { workspace.openNote(otherNoteId) })
        val otherTab = compose.runOnIdle {
            val state = workspace.state.value
            val tab = state.tabs.values.single { it.noteId == otherNoteId }
            WorkspaceTabRef(state.workspaceId, state.focusedPaneId, tab.tabId, otherNoteId)
        }
        waitCanvasLoaded(workspace, otherTab)
        compose.runOnIdle { workspace.activate(scrolledTab) }
        waitCanvasLoaded(workspace, scrolledTab)

        // Finger panning, slow enough not to fling: well past the first page.
        val screen = compose.runOnIdle {
            val root = compose.activity.window.decorView
            Offset(root.width / 2f, root.height / 2f)
        }
        repeat(4) {
            fingerDrag(from = screen + Offset(0f, screen.y * 0.5f), to = screen - Offset(0f, screen.y * 0.5f))
            compose.waitForIdle()
        }

        val pageHeight = compose.runOnIdle {
            requireNotNull(workspace.sessionRegistry.tabRuntime(scrolledTab.tabId).canvasUiState.savedCanvasPageHeight)
        }
        val before = settledViewport(workspace, scrolledTab)
        Log.i(TAG, "scrolled viewport=$before pageHeight=$pageHeight")
        assertTrue(
            "the pan did not leave the first page: $before, page height $pageHeight",
            before.screenOriginDocumentY > pageHeight,
        )

        compose.runOnIdle { workspace.activate(otherTab) }
        waitCanvasLoaded(workspace, otherTab)
        compose.waitUntil(timeoutMillis = 10_000L) {
            compose.runOnIdle {
                workspace.documentSession(scrolledNoteId).status == WorkspaceDocumentSessionStatus.Idle
            }
        }

        // What the system sends when the app's UI is hidden.
        compose.runOnUiThread {
            compose.activity.application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        }
        compose.waitUntil(timeoutMillis = 10_000L) {
            compose.runOnIdle {
                workspace.documentSession(scrolledNoteId).status == WorkspaceDocumentSessionStatus.Unloaded
            }
        }

        compose.runOnIdle { workspace.activate(scrolledTab) }
        waitCanvasLoaded(workspace, scrolledTab)
        compose.waitForIdle()

        val after = settledViewport(workspace, scrolledTab)
        Log.i(TAG, "reopened viewport=$after")
        assertEquals(before.scale, after.scale, 0.0001f)
        assertEquals(before.screenOriginDocumentX, after.screenOriginDocumentX, 0.5)
        assertEquals(before.screenOriginDocumentY, after.screenOriginDocumentY, 0.5)
        fixture.writeStateSnapshot(TestRun.runId, testId, "inactive-tab-viewport-e2e")
    }

    private fun settledViewport(workspace: WorkspaceViewModel, tab: WorkspaceTabRef): PreciseViewportPosition {
        fun read() = compose.runOnIdle {
            workspace.sessionRegistry.tabRuntime(tab.tabId).canvasUiState.preciseViewportPosition()
        }
        var last = read()
        compose.waitUntil(timeoutMillis = 10_000L) {
            Thread.sleep(250L)
            val now = read()
            (now == last).also { last = now }
        }
        return last
    }

    /** The tab's canvas is shown, its note read and its viewport placed. */
    private fun waitCanvasLoaded(workspace: WorkspaceViewModel, tab: WorkspaceTabRef) {
        val loading = compose.activity.getString(R.string.canvas_note_loading)
        compose.waitUntil(timeoutMillis = 30_000L) {
            compose.onAllNodesWithTag(AutomationTags.canvasSurface).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText(loading).fetchSemanticsNodes().isEmpty() &&
                compose.runOnIdle {
                    workspace.state.value.panes[tab.paneId]?.activeTabId == tab.tabId &&
                        workspace.documentSession(tab.noteId).loadCoordinator(DEFAULT_NOTE_BRANCH_ID)
                            .state is DocumentLoadState.Loaded &&
                        workspace.sessionRegistry.tabRuntime(tab.tabId).canvasUiState.initialViewportSet
                }
        }
    }

    /** One finger through the input system, as the canvas reads it, ending at rest so it does not fling. */
    private fun fingerDrag(from: Offset, to: Offset, steps: Int = 40) {
        val downTime = SystemClock.uptimeMillis()
        fun send(action: Int, point: Offset) {
            val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val coords = MotionEvent.PointerCoords().apply { x = point.x; y = point.y; pressure = 0.7f; size = 0.1f }
            val event = MotionEvent.obtain(
                downTime, SystemClock.uptimeMillis(), action, 1, arrayOf(properties), arrayOf(coords),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            try {
                assertTrue(InstrumentationRegistry.getInstrumentation().uiAutomation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
        send(MotionEvent.ACTION_DOWN, from)
        for (step in 1..steps) {
            SystemClock.sleep(16L)
            send(MotionEvent.ACTION_MOVE, from + (to - from) * (step / steps.toFloat()))
        }
        repeat(8) {
            SystemClock.sleep(16L)
            send(MotionEvent.ACTION_MOVE, to)
        }
        send(MotionEvent.ACTION_UP, to)
    }

    private companion object {
        const val TAG = "InactiveTabViewportE2e"
    }
}
