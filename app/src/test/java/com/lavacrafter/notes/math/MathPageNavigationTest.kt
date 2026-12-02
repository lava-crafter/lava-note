// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.SemanticsProperties
import com.lavacrafter.notes.MathPageScreen
import com.lavacrafter.notes.R
import com.lavacrafter.notes.app.LavaNoteTheme
import androidx.room.Room
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.MathPageStateStore
import com.lavacrafter.notes.workspace.WorkspaceRepository
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.workspace.MathNavigationSnapshot
import com.lavacrafter.notes.workspace.MathPageViewportSnapshot
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w800dp-h1200dp")
class MathPageNavigationTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun savedViewportIsCenteredUsingTheActualCanvasSize() {
        val context = RuntimeEnvironment.getApplication()
        val repository = NoteContentRepository(context, StrokeManager())
        val navigation = WorkspaceRepository(Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build().workspaceDao())
        val store = MathPageStateStore(repository, navigation)
        val noteId = 9_871_236L
        NoteContentFileStore(context).deleteNoteFiles(noteId)
        val first = runBlocking { repository.ensureDefaultMathWorkspacePage(noteId) }
        val saved = MathPageViewportSnapshot(first.workspacePageId, 64f, 5.0, 7.0, 800f, 600f)
        runBlocking { navigation.saveMathNavigation(noteId, MathNavigationSnapshot(first.workspacePageId, mapOf(first.workspacePageId to saved))) }
        composeRule.setContent {
            LavaNoteTheme(com.lavacrafter.notes.SettingsUiState()) {
                MathPageScreen(noteId, first.workspaceId, first.workspacePageId,
                    repository, store, AppPreferences(context), null, {}, {}, {},
                    manageWindowExperience = false)
            }
        }
        composeRule.waitUntil(20_000) {
            composeRule.onAllNodesWithTag("math_new_page").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onNodeWithTag("math_new_page").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Disabled) == null
        }
        composeRule.onNodeWithText(context.getString(R.string.math_pages)).performClick()
        composeRule.waitUntil(20_000) {
            composeRule.waitForIdle()
            runBlocking { store.loadNavigation(noteId).viewports[first.workspacePageId]?.height?.let { it != 600f } == true }
        }
        val viewport = runBlocking { store.loadNavigation(noteId).viewports.getValue(first.workspacePageId) }
        assertEquals(first.workspacePageId, runBlocking { store.loadNavigation(noteId).lastPageId })
        assertEquals(64f, viewport.scale, 0f)
        assertEquals(5.0, viewport.centerX, 0.001)
        assertEquals(7.0, viewport.centerY, 0.001)
        org.junit.Assert.assertTrue(viewport.width > 1 && viewport.height > 1)
    }

    @Test
    fun openingASourcePageRecordsSelectionBeforeAnyEdit() {
        val context = RuntimeEnvironment.getApplication()
        val repository = NoteContentRepository(context, StrokeManager())
        val navigation = WorkspaceRepository(Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build().workspaceDao())
        val store = MathPageStateStore(repository, navigation)
        val noteId = 9_871_237L
        NoteContentFileStore(context).deleteNoteFiles(noteId)
        runBlocking { repository.ensureDefaultMathWorkspacePage(noteId) }
        val second = runBlocking { repository.createMathWorkspacePage(noteId, DEFAULT_MATH_WORKSPACE_ID) }
        composeRule.setContent {
            LavaNoteTheme(com.lavacrafter.notes.SettingsUiState()) {
                MathPageScreen(noteId, second.workspaceId, second.workspacePageId,
                    repository, store, AppPreferences(context), null, {}, {}, {}, manageWindowExperience = false)
            }
        }
        composeRule.waitUntil(20_000) {
            composeRule.waitForIdle()
            runBlocking { store.loadNavigation(noteId).lastPageId == second.workspacePageId }
        }
        composeRule.onNodeWithTag("math_page_tab_${second.workspacePageId}").assertIsSelected()
    }

    @Test
    fun legacySourcePagesRemainUsableWithoutTheFormerDefaultWorkspace() {
        val context = RuntimeEnvironment.getApplication()
        val repository = NoteContentRepository(context, StrokeManager())
        val navigation = WorkspaceRepository(Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build().workspaceDao())
        val store = MathPageStateStore(repository, navigation)
        val noteId = 9_871_235L
        NoteContentFileStore(context).deleteNoteFiles(noteId)
        runBlocking { repository.loadPageContents(noteId) }
        val workspace = runBlocking { repository.createMathWorkspace(noteId, "Legacy") }
        val first = runBlocking { repository.loadMathWorkspacePages(noteId, workspace.workspaceId).first() }
        runBlocking { repository.deleteMathWorkspace(noteId, DEFAULT_MATH_WORKSPACE_ID) }
        composeRule.setContent {
            LavaNoteTheme(com.lavacrafter.notes.SettingsUiState()) {
                MathPageScreen(noteId, DEFAULT_MATH_WORKSPACE_ID, DEFAULT_MATH_WORKSPACE_PAGE_ID,
                    repository, store, AppPreferences(context), null, {}, {}, {}, manageWindowExperience = false)
            }
        }
        composeRule.waitUntil(20_000) {
            composeRule.onAllNodesWithTag("math_new_page").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onNodeWithTag("math_new_page").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Disabled) == null
        }
        composeRule.onNodeWithTag("math_page_tab_${first.workspacePageId}").assertIsSelected()
        composeRule.onNodeWithTag("math_new_page").performClick()
        composeRule.waitUntil(20_000) {
            composeRule.waitForIdle()
            runBlocking { repository.loadMathWorkspacePages(noteId, workspace.workspaceId).size == 2 }
        }
        assertEquals(1, runBlocking { repository.loadMathWorkspaces(noteId).size })
    }

    @Test
    fun newPageCreatesAnIndependentPersistedPaper() {
        val context = RuntimeEnvironment.getApplication()
        val repository = NoteContentRepository(context, StrokeManager())
        val navigation = WorkspaceRepository(Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build().workspaceDao())
        val store = MathPageStateStore(repository, navigation)
        val noteId = 9_871_234L
        NoteContentFileStore(context).deleteNoteFiles(noteId)
        val first = runBlocking { repository.ensureDefaultMathWorkspacePage(noteId) }
        composeRule.setContent {
            LavaNoteTheme(com.lavacrafter.notes.SettingsUiState()) {
                MathPageScreen(
                    noteId = noteId,
                    workspaceId = first.workspaceId,
                    workspacePageId = first.workspacePageId,
                    contentRepository = repository,
                    pageStateStore = store,
                    appPreferences = AppPreferences(context),
                    returnTarget = null,
                    onConfirmEmbedSelection = {},
                    onNavigateBack = {},
                    onPreviewPathUpdated = {},
                    manageWindowExperience = false,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.waitUntil(20_000) {
            composeRule.onAllNodesWithTag("math_new_page").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onNodeWithTag("math_new_page").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Disabled) == null
        }
        composeRule.onNodeWithText(context.getString(R.string.math_toolbar_new_page)).performClick()
        composeRule.waitUntil(20_000) {
            composeRule.waitForIdle()
            runBlocking { repository.loadMathWorkspacePages(noteId, first.workspaceId).size == 2 }
        }
        assertEquals(2, runBlocking { repository.loadMathWorkspacePages(noteId, first.workspaceId).size })
        assertEquals(emptyList<MathWidget>(), runBlocking {
            repository.loadMathWorkspaceWidgets(noteId, first.workspaceId, first.workspacePageId)
        })
    }
}
