// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.tools

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.data.AppPreferences
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertSame
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SharedCanvasBrushStateTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun closingPaneAKeepsPaneBSettingsThatWereAlreadySaved() = assertClosingOldPaneKeepsLatest(pending = false)

    @Test
    fun closingPaneADoesNotCancelPaneBPendingSave() = assertClosingOldPaneKeepsLatest(pending = true)

    @Test
    fun loadingAgainKeepsTheSharedLiveSettingsAndPresetObjects() = runBlocking {
        val preferences = AppPreferences(isolatedContext())
        preferences.setBrushSettings(CanvasBrushState().snapshot())
        val controller = CanvasBrushController(CanvasBrushState(), preferences)
        controller.load()
        val pen = controller.state.penPresets[0]
        pen.rename("尚未保存")
        controller.load()
        assertSame(pen, controller.state.penPresets[0])
        assertEquals("尚未保存", controller.state.penPresets[0].name)
    }

    private fun assertClosingOldPaneKeepsLatest(pending: Boolean) {
        val preferences = AppPreferences(isolatedContext())
        runBlocking { preferences.setBrushSettings(CanvasBrushState().snapshot()) }
        val sharedController = CanvasBrushController(CanvasBrushState(), preferences)
        runBlocking { sharedController.load() }
        val showA = mutableStateOf(true)
        lateinit var stateA: CanvasBrushState
        lateinit var stateB: CanvasBrushState
        lateinit var controllerB: CanvasBrushController
        composeRule.setContent {
            CanvasBrushSettingsEffect(sharedController)
            Row {
                if (showA.value) key("A") { Pane(1, sharedController) { state, _ -> stateA = state } }
                key("B") { Pane(2, sharedController) { state, controller -> stateB = state; controllerB = controller } }
            }
        }
        composeRule.onNodeWithTag("pane-1").assertExists()
        composeRule.onNodeWithTag("pane-2").assertExists()
        composeRule.runOnIdle {
            stateB.penPresets[0].rename("草稿")
            stateB.markPenEdited(stateB.penPresets[0].id)
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        composeRule.runOnIdle { controllerB.saveDebounced(stateB.snapshot()) }
        if (!pending) {
            assertEquals("草稿", runBlocking { preferences.loadBrushSettings() }.penPresets[0].name)
        }
        composeRule.runOnIdle {
            if (pending) controllerB.saveDebounced(stateB.snapshot())
            showA.value = false
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag("pane-1").assertDoesNotExist()
        composeRule.onNodeWithTag("pane-2").assertExists()
        assertSame(stateA, stateB)
        assertEquals("草稿", stateA.penPresets[0].name)
        assertEquals("草稿", stateB.penPresets[0].name)
        assertEquals("草稿", runBlocking { preferences.loadBrushSettings() }.penPresets[0].name)
    }

    @Composable
    private fun Pane(noteId: Long, controller: CanvasBrushController, capture: (CanvasBrushState, CanvasBrushController) -> Unit) {
        val state = controller.state
        capture(state, controller)
        Box(Modifier.size(100.dp).testTag("pane-$noteId")) { Text(state.penPresets[0].name.orEmpty()) }
    }

    private fun isolatedContext(): Context {
        val base = RuntimeEnvironment.getApplication()
        return object : ContextWrapper(base) {
            private val directory = File(base.cacheDir, "shared-brush-${UUID.randomUUID()}").apply(File::mkdirs)
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = directory
        }
    }
}
