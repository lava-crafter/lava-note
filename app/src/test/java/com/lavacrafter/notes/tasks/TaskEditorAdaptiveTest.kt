// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.editor.*
import com.lavacrafter.notes.tasks.editor.ui.TaskEditorScreen
import com.lavacrafter.notes.references.TargetPresentations
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TaskEditorAdaptiveTest {
    @get:Rule val compose = createComposeRule()
    private fun form(width: Int, height: Int, dark: Boolean) {
        val value = TaskEditValues(title = "Title", description = "Long text\n".repeat(25), materials = "Materials", materialsEnabled = true)
        val state = TaskEditorUiState(TaskEditorSession("session", creationId = "creation", value = value), snapshot = TaskDefaults.snapshot(), loading = false)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.8f)) {
                MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                    Box(Modifier.requiredSize(width.dp, height.dp)) {
                        TaskEditorScreen(state, emptyList(), emptyList(), TargetPresentations(emptyList()), TaskTime(),
                            onEdit = {}, onRequestLeave = {}, onReloadLatest = {}, onDismissError = {},
                            onAddTarget = { _, _, _ -> }, onRemoveLink = {}, onCreateLinkedNote = { _, _, _ -> })
                    }
                }
            }
        }
        compose.onNodeWithTag("task-editor-create-material").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("task-editor-time").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("task-editor-save-status").performScrollTo().assertIsDisplayed()
    }
    @Test fun narrowDarkLargeFontReducedHeightKeepsCompleteDetailReachable() = form(360, 320, true)
    @Test
    @Config(sdk = [35], qualifiers = "w1200dp-h800dp")
    fun wideLightLargeFontSideDetailKeepsCompleteDetailReachable() = form(520, 600, false)
}
