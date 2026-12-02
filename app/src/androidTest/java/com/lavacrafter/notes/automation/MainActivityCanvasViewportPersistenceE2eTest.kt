// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.workspace.WorkspaceSnapshotCodec
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@LargeTest
class MainActivityCanvasViewportPersistenceE2eTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()
    private var originalStylusOnly: Boolean? = null

    @After
    fun restoreStylusOnlyPreference() {
        originalStylusOnly?.let { original ->
            runBlocking { AppPreferences(composeRule.activity).setStylusOnly(original) }
        }
    }

    @Test
    fun panPersistsPreciseCanvasViewportAcrossActivityRecreateWithoutReadingPollution() {
        val fixture = DeviceTestFixture()
        val testId = "CANVAS-VIEWPORT-E2E-01"
        fixture.reset(TestRun.runId, testId)
        val preferences = AppPreferences(fixture.context)
        originalStylusOnly = runBlocking { preferences.isStylusOnly.first() }
        runBlocking { preferences.setStylusOnly(true) }
        val noteId = fixture.seedMultiPageNote(TestRun.runId, testId, "Viewport automation note", pageCount = 3)

        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty()
        }

        val surface = composeRule.onAllNodesWithTag("canvas-surface")[0]
        surface.assertIsDisplayed().performTouchInput {
            down(center)
            moveBy(Offset(-80f, -420f), delayMillis = 240L)
            moveBy(Offset(-40f, -260f), delayMillis = 240L)
            up()
        }

        composeRule.waitUntil(timeoutMillis = 10_000L) {
            runBlocking {
                fixture.database.workspaceDao().getNoteLastSession(noteId)?.let {
                    WorkspaceSnapshotCodec.decodeTabViewState(it.stateBlob)?.canvasViewport != null
                } == true
            }
        }
        val persistedBeforeRecreate = runBlocking {
            requireNotNull(fixture.database.workspaceDao().getNoteLastSession(noteId))
                .let { requireNotNull(WorkspaceSnapshotCodec.decodeTabViewState(it.stateBlob)).canvasViewport }
                .let(::requireNotNull)
        }
        assertNotNull(persistedBeforeRecreate)
        assertTrue(persistedBeforeRecreate.originY.isFinite())

        composeRule.activityRule.scenario.recreate()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        val persistedAfterRecreate = runBlocking {
            requireNotNull(fixture.database.workspaceDao().getNoteLastSession(noteId))
                .let { requireNotNull(WorkspaceSnapshotCodec.decodeTabViewState(it.stateBlob)).canvasViewport }
                .let(::requireNotNull)
        }
        assertEquals(persistedBeforeRecreate, persistedAfterRecreate)
        fixture.writeStateSnapshot(TestRun.runId, testId, "canvas-viewport-e2e")
    }
}
