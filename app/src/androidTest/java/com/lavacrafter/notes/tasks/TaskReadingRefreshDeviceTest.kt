// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.ThemeMode
import com.lavacrafter.notes.references.TargetPresentations
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.editor.*
import com.lavacrafter.notes.tasks.editor.ui.TaskEditorScreen
import com.lavacrafter.notes.tasks.ui.TaskTagChip
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TaskReadingRefreshDeviceTest {
    private val dark get() = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("taskTheme") == "dark"
    @org.junit.Before fun verifySystemFont() {
        com.lavacrafter.notes.prepareUiPhase2Orientation()
        com.lavacrafter.notes.assertUiPhase2Orientation()
        val expected = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("taskSystemFontScale")?.toFloatOrNull() ?: return
        assertEquals(expected, androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.fontScale, .01f)
    }
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun readingSectionsSaveStatusAndOverflowRemainClearAtLargeFont() {
        val task = TaskRecord("task", "Task with a long title for the reading layout", 1, 1, description = "# Description heading\n\nBody text")
        val snapshot = TaskSnapshot(TaskRoles("status", "done", "default", "board"), tasks = mapOf(task.id to task))
        var chosen: TaskDetailAction? = null
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("taskFontScale")?.toFloatOrNull() ?: density.fontScale)) {
                com.lavacrafter.notes.app.LavaNoteTheme(com.lavacrafter.notes.SettingsUiState(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT)) { Box(Modifier.width(320.dp)) {
                    TaskEditorScreen(TaskEditorUiState(TaskEditorSession("session", task.id, "created", value = TaskEditValues.from(snapshot, task.id)),
                        snapshot, loading = false, editing = false), emptyList(), emptyList(), TargetPresentations(emptyList()), TaskTime(),
                        onEdit = {}, onRequestLeave = {}, onReloadLatest = {}, onDismissError = {}, onAddTarget = { _, _, _ -> },
                        onRemoveLink = {}, onCreateLinkedNote = { _, _, _ -> }, onAction = { chosen = it })
                } }
            }
        }
        val row = compose.onNodeWithTag("task-editor-save-status-row").fetchSemanticsNode().boundsInRoot
        val text = compose.onNodeWithTag("task-editor-save-status").fetchSemanticsNode().boundsInRoot
        assertTrue(text.left >= row.left && text.right <= row.right)
        assertTrue(text.top >= row.top && text.bottom <= row.bottom)
        compose.onNodeWithTag("task-editor-edit").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("task-detail-complete").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("lava-menu-item:task-copy").assertDoesNotExist()
        compose.onNodeWithTag("task-detail-more").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("lava-menu-item:task-copy").fetchSemanticsNodes().any { it.boundsInRoot.height > 0f } }
        com.lavacrafter.notes.captureUiPhase2Screenshot("task-reading-overflow")
        compose.onNodeWithTag("lava-menu-item:task-copy").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("lava-menu-item:task-delete").performScrollTo().performClick()
        assertEquals(TaskDetailAction.Delete, chosen)
        compose.onNodeWithTag("task-detail-description-section").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Description heading").assertExists()
        compose.onNodeWithTag("task-detail-links:description").assertDoesNotExist()
        com.lavacrafter.notes.captureUiPhase2Screenshot("task-reading-sections-large-font")
    }

    @Test fun tagPillsFlowHorizontallyWrapAndExposeNoClickAction() {
        val tags = listOf(TaskTag("a", "group", "A"), TaskTag("b", "group", "B"), TaskTag("c", "group", "A long label that should wrap"))
        compose.setContent { com.lavacrafter.notes.app.LavaNoteTheme(com.lavacrafter.notes.SettingsUiState(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT)) {
            FlowRow(Modifier.width(240.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                tags.forEach { TaskTagChip(it) }
            }
        } }
        val first = compose.onNodeWithTag("task-tag:a").fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithTag("task-tag:b").fetchSemanticsNode().boundsInRoot
        val last = compose.onNodeWithTag("task-tag:c").fetchSemanticsNode().boundsInRoot
        assertEquals(first.top, second.top, 1f)
        assertTrue(second.left >= first.right)
        assertTrue(last.top >= first.bottom)
        tags.forEach { compose.onNodeWithTag("task-tag:${it.id}").assert(hasNoClickAction()) }
        com.lavacrafter.notes.captureUiPhase2Screenshot("task-tag-horizontal-wrap")
    }
}
