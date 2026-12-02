// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.library.ui.NoteBrowser
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class NoteBrowserComposeUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @org.junit.Before fun prepareOrientation() = com.lavacrafter.notes.prepareUiPhase2Orientation()
    @org.junit.After fun verifyOrientation() = com.lavacrafter.notes.assertUiPhase2Orientation()
    private val folders = listOf(FolderEntity(1, "Root"), FolderEntity(2, "Second", 1), FolderEntity(3, "Third", 2), FolderEntity(4, "Other root"))
    private val notes = listOf(BrowserNote("11", "Same title", 3), BrowserNote("12", "Same title", 4), BrowserNote("13", "Top note", 1))

    @Test fun workspaceFoldStateSurvivesWorkspaceSwitchAndRestoration() {
        val workspace = mutableStateOf("first")
        val restoration = androidx.compose.ui.test.junit4.StateRestorationTester(compose)
        restoration.setContent {
            val expansion = com.lavacrafter.notes.library.ui.rememberWorkspaceNoteBrowserExpansionState(workspace.value)
            NoteBrowser(folders, notes, {}, Modifier.width(340.dp).height(600.dp), expansionState = expansion)
        }
        compose.onNodeWithTag("note-browser-toggle:1").performClick()
        compose.onNodeWithTag("note-browser-toggle:2").assertExists()
        compose.runOnIdle { workspace.value = "second" }
        compose.onNodeWithTag("note-browser-toggle:2").assertDoesNotExist()
        compose.runOnIdle { workspace.value = "first" }
        compose.onNodeWithTag("note-browser-toggle:2").assertExists()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("note-browser-toggle:2").assertExists()
    }

    @Test fun folderSearchShowsFullPathAndUsesCustomIconWithExplicitConfirmation() {
        var chosen: Long? = null
        compose.setContent {
            androidx.compose.material3.MaterialTheme {
                com.lavacrafter.notes.FolderPickerDialog(
                    folders.map { if (it.id == 3L) it.copy(iconName = "star", iconColor = "#E91E63") else it },
                    onDismiss = {}, onFolderSelected = { chosen = it },
                )
            }
        }
        compose.onNodeWithText(compose.activity.getString(com.lavacrafter.notes.R.string.common_confirm)).assertIsNotEnabled()
        compose.onNodeWithTag("note-browser-root").assertTextEquals(compose.activity.getString(com.lavacrafter.notes.R.string.task_editor_library_root))
        compose.onNodeWithTag("note-browser-root").performClick()
        compose.onNodeWithText(compose.activity.getString(com.lavacrafter.notes.R.string.common_confirm)).assertIsEnabled()
        compose.onNodeWithTag("note-browser-search").performTextInput("Third")
        compose.onNodeWithTag("note-browser-search").performImeAction()
        androidx.test.uiautomator.UiDevice.getInstance(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()).waitForIdle(2_000)
        compose.onNodeWithTag("note-browser-list").performScrollToKey("folder:3")
        compose.onNodeWithText("Root / Second").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("note-browser-folder-icon:3:star", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("note-browser-select-folder:3").performScrollTo().performClick()
        compose.onNodeWithText("Root / Second / Third").assertIsDisplayed()
        assertNull(chosen)
        compose.onNodeWithText(compose.activity.getString(com.lavacrafter.notes.R.string.common_confirm)).performClick()
        assertEquals(3L, chosen)
    }

    @Test fun openTabsRevealTheirPathsAndManualFoldIsRespectedUntilFocusChanges() {
        val open = mutableStateOf(setOf("11", "12"))
        val current = mutableStateOf("11")
        compose.setContent { NoteBrowser(folders, notes, {}, Modifier.width(340.dp).height(600.dp),
            currentNoteId = current.value, openNoteIds = open.value) }
        compose.onNodeWithTag("note-browser-tree:11").assertExists()
        compose.onNodeWithTag("note-browser-tree:12").assertExists()
        compose.onNodeWithTag("note-browser-toggle:1").performScrollTo().performClick()
        compose.onNodeWithTag("note-browser-tree:11").assertDoesNotExist()
        compose.runOnIdle { current.value = "12" }
        compose.onNodeWithTag("note-browser-tree:11").assertDoesNotExist()
        compose.runOnIdle { current.value = "11" }
        compose.onNodeWithTag("note-browser-tree:11").assertExists()
        compose.runOnIdle { open.value = setOf("11") }
        compose.onNodeWithTag("note-browser-tree:12").assertDoesNotExist()
    }

    @Test fun largeFontFolderSelectionRemainsReachable() {
        var selected: Long? = null
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, 1.8f)) {
                androidx.compose.material3.MaterialTheme {
                    androidx.compose.material3.Surface(Modifier.width(320.dp).height(300.dp)) {
                        NoteBrowser(folders, emptyList(), {}, foldersOnly = true, onFolderSelected = { selected = it })
                    }
                }
            }
        }
        compose.onNodeWithTag("note-browser-toggle:1").performScrollTo().performClick()
        compose.onNodeWithTag("note-browser-list").performScrollToKey("folder:2")
        compose.onNodeWithTag("note-browser-toggle:2").assertIsDisplayed().performClick()
        compose.onNodeWithTag("note-browser-list").performScrollToKey("folder:3")
        compose.onNodeWithTag("note-browser-select-folder:3").assertIsDisplayed().performClick()
        assertEquals(3L, selected)
        compose.onNodeWithText("Third").assertIsDisplayed()
        com.lavacrafter.notes.captureUiPhase2Screenshot("note-browser-large-font-folder-selection")
    }

    @Test fun sidebarRecentNotePreservesLongPressDragAndExactIdentity() {
        var dragged: Long? = null
        var ended = 0
        var opened: Long? = null
        compose.setContent {
            com.lavacrafter.notes.workspace.ui.NotesSidebarContent(folders,
                listOf(com.lavacrafter.notes.data.NoteEntity(11, "Drag note", 3)), { opened = it },
                recentNoteIds = listOf(11), onNoteDragStart = { id, _, _ -> dragged = id }, onNoteDragEnd = { ended++ })
        }
        compose.onNodeWithTag("note-browser-recent:11").performTouchInput {
            down(center); advanceEventTime(650); moveBy(androidx.compose.ui.geometry.Offset(30f, 20f)); advanceEventTime(100); up()
        }
        assertEquals(11L, dragged)
        assertEquals(1, ended)
        assertNull(opened)
    }

    @Test fun defaultHierarchyAndSearchRestoreUserCollapseState() {
        compose.setContent { NoteBrowser(folders, notes, {}, Modifier.width(340.dp).height(600.dp)) }
        compose.onNodeWithTag("note-browser-toggle:2").assertDoesNotExist()
        compose.onNodeWithTag("note-browser-toggle:1").performClick()
        compose.onNodeWithTag("note-browser-toggle:2").assertIsDisplayed()
        compose.onNodeWithTag("note-browser-toggle:3").assertDoesNotExist()
        compose.onNodeWithTag("note-browser-toggle:2").performClick()
        compose.onNodeWithTag("note-browser-toggle:3").assertIsDisplayed().performClick()
        compose.onNodeWithTag("note-browser-list").performScrollToNode(hasTestTag("note-browser-tree:11"))
        compose.onNodeWithTag("note-browser-tree:11").assertIsDisplayed()
        compose.onNodeWithTag("note-browser-search").performTextInput("Same")
        compose.onNodeWithTag("note-browser-search").performImeAction()
        compose.onNodeWithText("Root / Second / Third").assertIsDisplayed()
        compose.onNodeWithText("Other root").assertIsDisplayed()
        com.lavacrafter.notes.captureUiPhase2Screenshot("note-browser-search-paths")
        compose.onNodeWithTag("note-browser-search").performTextClearance()
        compose.onNodeWithTag("note-browser-list").performScrollToNode(hasTestTag("note-browser-tree:11"))
        compose.onNodeWithTag("note-browser-tree:11").assertIsDisplayed()
        compose.onNodeWithTag("note-browser-toggle:2").performScrollTo().performClick()
        compose.onNodeWithTag("note-browser-search").performTextInput("Same")
        compose.onNodeWithTag("note-browser-search").performTextClearance()
        compose.onNodeWithTag("note-browser-tree:11").assertDoesNotExist()
    }

    @Test fun currentNoteIsRevealedAndSelectedWithoutStealingLaterScroll() {
        compose.setContent { NoteBrowser(folders, notes, {}, Modifier.width(340.dp).height(350.dp), currentNoteId = "11") }
        compose.onNodeWithTag("note-browser-tree:11").assertIsDisplayed().assertIsSelected()
        compose.onNodeWithTag("note-browser-toggle:2").performScrollTo().performClick()
        compose.onNodeWithTag("note-browser-tree:11").assertDoesNotExist()
    }

    @Test fun recentAndSearchOpenTheExactIdentity() {
        var opened: String? = null
        compose.setContent { NoteBrowser(folders, notes, { opened = it }, Modifier.width(340.dp).height(600.dp), recentNoteIds = listOf(12, 999, 11)) }
        val first = compose.onNodeWithTag("note-browser-recent:12").fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithTag("note-browser-recent:11").fetchSemanticsNode().boundsInRoot
        assertTrue(first.top < second.top)
        com.lavacrafter.notes.captureUiPhase2Screenshot("note-browser-recent-and-tree")
        compose.onNodeWithTag("note-browser-recent:12").performClick()
        assertEquals("12", opened)
        compose.onNodeWithTag("note-browser-search").performTextInput("Same")
        compose.onNodeWithTag("note-browser-search:11").performClick()
        assertEquals("11", opened)
    }

    @Test fun folderSelectionIsSeparateFromExpansionAndSurvivesReopen() {
        var selected: Long? = null
        val shown = mutableStateOf(true)
        compose.setContent {
            val holder = rememberSaveableStateHolder()
            if (shown.value) holder.SaveableStateProvider("browser") {
                NoteBrowser(folders, emptyList(), {}, Modifier.width(340.dp).height(500.dp), foldersOnly = true,
                    onFolderSelected = { selected = it })
            }
        }
        compose.onNodeWithTag("note-browser-toggle:1").performClick()
        compose.onNodeWithTag("note-browser-toggle:2").performClick()
        assertNull(selected)
        compose.onNodeWithTag("note-browser-select-folder:3").performClick()
        assertEquals(3L, selected)
        compose.runOnIdle { shown.value = false }
        compose.runOnIdle { shown.value = true }
        compose.onNodeWithTag("note-browser-select-folder:3").assertIsDisplayed()
        compose.onNodeWithTag("note-browser-root").performClick()
        assertNull(selected)
    }
}
