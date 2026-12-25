// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.sidebar

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.canvas.ui.CanvasSidebar
import com.lavacrafter.notes.canvas.ui.CanvasSidebarMode
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TaskSidebarScreenTest {
    @get:Rule val compose = createComposeRule()
    private val task = TaskRecord("one", "Related task", 1, 1)
    private val entry = TaskSidebarEntry(task, false,
        listOf(TaskTag("status", "s", "ready"), TaskTag("disabled", "c", "Old tag", enabled = false)),
        listOf(TaskBoard("global", "Global board", "all"), TaskBoard("school", "School board", "all")),
        setOf(TaskLinkRoles.DESCRIPTION, TaskLinkRoles.MATERIAL), emptyList())
    private val presentations = TargetPresentations(emptyList())

    @Test fun relatedControlsRolesBoardsAndTaskActionsAreReachable() {
        var opened: String? = null; var completed: String? = null; var reopened: String? = null
        val created = mutableListOf<String?>()
        val state = mutableStateOf(TaskSidebarState(noteId = 1, entries = listOf(entry)))
        compose.setContent { LavaNoteTheme(SettingsUiState()) {
            TaskSidebarScreen(state.value, TaskTime(), presentations,
                onMode = { state.value = state.value.copy(mode = it) },
                onIncludeCompleted = { state.value = state.value.copy(includeCompleted = it) },
                onOpen = { opened = it }, onComplete = { completed = it }, onReopen = { reopened = it },
                onNew = { created += it }, onExpand = { _, _ -> }, onOpenTarget = {}, onDismissError = {}, boards = entry.boards)
        } }
        compose.onNodeWithTag("task-sidebar-new").performClick()
        compose.onNodeWithTag("task-sidebar-new-in").performClick()
        compose.onNodeWithTag("lava-menu-item:board:school").performClick()
        assertEquals("at once on the global board, or on the one chosen", listOf(null, "school"), created)
        compose.onNodeWithTag("task-sidebar-include-completed").performClick()
        assertTrue(state.value.includeCompleted)
        compose.onNodeWithText("Description · Material").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Boards: Global board, School board").assertExists()
        compose.onNodeWithText("ready · Old tag (disabled)").assertExists()
        compose.onNodeWithTag("task-sidebar-open:one").performScrollTo().performClick(); assertEquals("one", opened)
        compose.onNodeWithTag("task-sidebar-toggle:one").performClick(); assertEquals("one", completed)
        compose.runOnIdle { state.value = state.value.copy(entries = listOf(entry.copy(completed = true))) }
        compose.onNodeWithTag("task-sidebar-toggle:one").performClick(); assertEquals("one", reopened)
        compose.onNodeWithText("All remaining").performScrollTo().performClick()
        compose.onNodeWithTag("task-sidebar-include-completed").assertDoesNotExist()
    }

    @Test fun materialsExpandAndUnavailableTargetsCannotOpen() {
        val missing = ObjectReference("missing", ObjectIdentity(ObjectKinds.TASK, "one"), ObjectIdentity("attachment.future", "gone"), TaskLinkRoles.MATERIAL, true)
        val available = ObjectReference("live", missing.source, ObjectIdentity(ObjectKinds.NOTE, "2"), TaskLinkRoles.MATERIAL)
        val state = mutableStateOf(TaskSidebarState(noteId = 1, entries = listOf(entry.copy(materialCount = 2))))
        var opened: ObjectReference? = null
        compose.setContent { LavaNoteTheme(SettingsUiState()) {
            TaskSidebarScreen(state.value, TaskTime(), presentations, {}, {}, {}, {}, {}, {},
                onExpand = { id, expanded -> state.value = state.value.copy(expandedTaskIds = if (expanded) setOf(id) else emptySet(),
                    entries = listOf(entry.copy(materialCount = 2, otherTargets = listOf(
                        TaskSidebarTarget(missing, ResolvedTarget(missing.target, "Missing attachment", TargetAvailability.MISSING)),
                        TaskSidebarTarget(available, ResolvedTarget(available.target, "Other note", TargetAvailability.ACTIVE)))))) },
                onOpenTarget = { opened = it }, onDismissError = {})
        } }
        compose.onNodeWithText("Missing attachment · attachment.future").assertDoesNotExist()
        compose.onNodeWithTag("task-sidebar-materials:one").performScrollTo().performClick()
        compose.onNodeWithText("Missing attachment · attachment.future").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Other note · ${ObjectKinds.NOTE}").performScrollTo().performClick()
        assertEquals(available, opened)
    }

    @Test fun allThreeCanvasTabsRemainAccessibleInOneRowInANarrowLargeFontSidebar() {
        var mode by mutableStateOf(CanvasSidebarMode.Pages)
        compose.setContent { LavaNoteTheme(SettingsUiState()) {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.8f)) {
                Box(Modifier.width(320.dp)) {
                    CanvasSidebar(
                        mode = mode,
                        onModeChange = { mode = it },
                        notesContent = { androidx.compose.material3.Text("Notes content") },
                        pagesContent = { androidx.compose.material3.Text("Pages content") },
                        branchesContent = { androidx.compose.material3.Text("Branches content") },
                        showingBranches = false,
                        onShowingBranchesChange = {},
                        tasksContent = { androidx.compose.material3.Text("Tasks content") },
                    )
                }
            }
        } }
        val tops = listOf("Tasks", "Notes", "Pages").map { label ->
            compose.onNodeWithContentDescription(label).assertIsDisplayed().performClick().assertIsSelected()
                .fetchSemanticsNode().boundsInRoot.top
        }
        assertEquals(1, tops.distinct().size)
    }

    @Test fun materialTextWithoutLinksCanBeExpandedWithoutCopyingAnEditor() {
        val state = mutableStateOf(TaskSidebarState(noteId = 1, entries = listOf(entry.copy(task = task.copy(materials = "Read chapter two")))))
        compose.setContent { LavaNoteTheme(SettingsUiState()) {
            TaskSidebarScreen(state.value, TaskTime(), presentations, {}, {}, {}, {}, {}, {},
                onExpand = { id, expanded -> state.value = state.value.copy(expandedTaskIds = if (expanded) setOf(id) else emptySet()) },
                onOpenTarget = {}, onDismissError = {})
        } }
        compose.onNodeWithText("Read chapter two").assertDoesNotExist()
        compose.onNodeWithTag("task-sidebar-materials:one").performScrollTo().performClick()
        compose.onNodeWithText("Read chapter two").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("task-editor-title").assertDoesNotExist()
    }
}
