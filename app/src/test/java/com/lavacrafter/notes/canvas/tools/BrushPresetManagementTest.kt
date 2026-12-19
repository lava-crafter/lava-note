// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.tools

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.canvas.ui.BrushSettingsPanel
import com.lavacrafter.notes.data.AdvancedPressureSettings
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.BrushKind
import com.lavacrafter.notes.model.ToolType
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BrushPresetManagementTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun pressureChangeSurvivesDisposalBeforeDebounceRuns() {
        val preferences = AppPreferences(isolatedContext())
        val state = CanvasBrushState()
        val controller = CanvasBrushController(state, preferences)
        val visible = mutableStateOf(true)
        runBlocking {
            preferences.setBrushSettings(state.snapshot())
            controller.load()
            assertEquals(state.snapshot(), preferences.brushSettings.first())
        }
        composeRule.setContent {
            if (visible.value) {
                CanvasBrushSettingsEffect(controller)
                Box(Modifier.testTag("brush-settings"))
            }
        }
        composeRule.onNodeWithTag("brush-settings").assertExists()
        val pressure = AdvancedPressureSettings(0.2f, 0.8f, 2f, 10f)
        composeRule.runOnIdle {
            state.penPresets[0].pressureSettings = pressure
            state.markPenEdited(state.penPresets[0].id)
            visible.value = false
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("brush-settings").assertDoesNotExist()
        runBlocking {
            preferences.loadBrushSettings()
            withTimeout(1_000) {
                preferences.brushSettings.first { it.penPresets.firstOrNull()?.pressureSettings == pressure }
            }
        }
    }

    @Test
    fun deletedLastPencilCanBeCreatedAgainAfterReload() {
        val preferences = AppPreferences(isolatedContext())
        val original = CanvasBrushState()
        original.deletePenPreset(BrushPresetId.DefaultPencil)
        runBlocking { preferences.setBrushSettings(original.snapshot()) }
        val state = CanvasBrushState().apply { restore(runBlocking { preferences.brushSettings.first() }) }
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                BrushSettingsPanel(
                    toolType = ToolType.PEN,
                    selectedPenPresetId = state.selectedPenPresetId,
                    onSelectedPenPresetIdChange = { state.selectedPenPresetId = it },
                    selectedHighlighterPresetId = state.selectedHighlighterPresetId,
                    onSelectedHighlighterPresetIdChange = { state.selectedHighlighterPresetId = it },
                    penPresets = state.penPresets, highlighterPresets = state.highlighterPresets,
                    onAddPenPreset = { state.addPenPreset(it) },
                )
            }
        }
        composeRule.onNodeWithTag("pen-preset-add").assertIsDisplayed()
        composeRule.onNodeWithTag("pen-preset-add").performClick()
        composeRule.runOnIdle {
            assertEquals(3, state.penPresets.size)
            // The new pen copies the last one edited; its page then makes it a pencil.
            state.changePenKind(state.selectedPenPresetId, BrushKind.PENCIL)
            assertEquals(BrushKind.PENCIL, state.selectedPenPreset().kind)
        }
    }

    @Test
    fun newPenSurvivesImmediateExit() = assertImmediateExitPersists { it.addPenPreset(BrushKind.PENCIL) }

    @Test
    fun newHighlighterSurvivesImmediateExit() = assertImmediateExitPersists { it.addPenPreset(BrushKind.HIGHLIGHTER) }

    @Test
    fun deletionSurvivesImmediateExit() = assertImmediateExitPersists { it.deletePenPreset(BrushPresetId.DefaultPencil) }

    @Test
    fun reorderingSurvivesImmediateExit() = assertImmediateExitPersists { it.movePenPreset(BrushPresetId.DefaultPen2, 0) }

    @Test
    fun renamingSurvivesImmediateExit() = assertImmediateExitPersists {
        it.penPresets[0].rename("速记")
        it.markPenEdited(it.penPresets[0].id)
    }

    @Test
    fun resetSurvivesImmediateExit() = assertImmediateExitPersists(
        prepare = { it.penPresets[0].pressureSettings = AdvancedPressureSettings(0.2f, 0.8f, 2f, 10f) },
        edit = {
            it.penPresets[0].pressureSettings = AdvancedPressureSettings()
            it.markPenEdited(it.penPresets[0].id)
        },
    )

    @Test
    fun recreatedPreferencesWaitForThePendingSaveBeforeLoading() = runBlocking {
        val context = isolatedContext()
        val preferences = AppPreferences(context)
        val state = CanvasBrushState()
        preferences.setBrushSettings(state.snapshot())
        state.penPresets[0].rename("等待保存")
        CanvasBrushController(state, preferences).saveDebounced(state.snapshot())
        val restored = CanvasBrushState()
        withTimeout(2_000) { CanvasBrushController(restored, AppPreferences(context)).load() }
        assertEquals(state.snapshot(), restored.snapshot())
    }

    @Test
    fun rapidUpdatesAndFlushKeepTheNewestCompleteSnapshot() = runBlocking {
        val preferences = AppPreferences(isolatedContext())
        val state = CanvasBrushState()
        val controller = CanvasBrushController(state, preferences)
        repeat(20) {
            state.penPresets[0].rename("笔$it")
            controller.saveDebounced(state.snapshot())
        }
        state.penPresets[0].pressureSettings = AdvancedPressureSettings(0.2f, 0.8f, 2f, 10f)
        state.movePenPreset(BrushPresetId.DefaultPencil, 0)
        controller.flush()
        assertEquals(state.snapshot(), withTimeout(2_000) { preferences.loadBrushSettings() })
    }

    private fun assertImmediateExitPersists(
        prepare: (CanvasBrushState) -> Unit = {},
        edit: (CanvasBrushState) -> Unit,
    ) {
        val context = isolatedContext()
        val preferences = AppPreferences(context)
        val state = CanvasBrushState().also(prepare)
        val controller = CanvasBrushController(state, preferences)
        val visible = mutableStateOf(true)
        runBlocking { preferences.setBrushSettings(state.snapshot()); controller.load() }
        composeRule.setContent {
            if (visible.value) {
                CanvasBrushSettingsEffect(controller)
                Box(Modifier.testTag("brush-settings"))
            }
        }
        composeRule.onNodeWithTag("brush-settings").assertExists()
        composeRule.runOnIdle { edit(state); visible.value = false }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag("brush-settings").assertDoesNotExist()
        val restored = CanvasBrushState()
        runBlocking {
            withTimeout(2_000) { CanvasBrushController(restored, AppPreferences(context)).load() }
        }
        assertEquals(state.snapshot(), restored.snapshot())
    }

    private fun isolatedContext(): Context {
        val base = RuntimeEnvironment.getApplication()
        return object : ContextWrapper(base) {
            private val directory = File(base.cacheDir, "brush-management-${UUID.randomUUID()}").apply(File::mkdirs)
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = directory
        }
    }
}
