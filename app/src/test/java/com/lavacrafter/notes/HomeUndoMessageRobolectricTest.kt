// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelStore
import com.lavacrafter.notes.app.AppContainer
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.library.LibraryRoot
import com.lavacrafter.notes.library.TRASH_FOLDER_ID
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The message with Undo has to be in reach after what it tells of. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomeUndoMessageRobolectricTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    @Config(qualifiers = "w700dp-h900dp-mdpi")
    fun anActionFromTheFloatingPaneClosesIt() {
        val done = mutableListOf<Long>()
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                HomeSidebar(
                    folders = listOf(FolderEntity(id = 1, name = "Physics")), selectedFolderId = HOME_FOLDER_ID,
                    windowClass = LavaWindowClass(LavaWindowWidthClass.MEDIUM), expandedFolderIds = emptySet(),
                    onFolderExpandedChange = { _, _ -> }, paneShown = null, onPaneShownChange = {}, onFolderSelected = {},
                    folderActions = { listOf(LavaContextAction("delete", "Delete", { done += it.id })) },
                ) { onToggle -> TextButton(onClick = { onToggle?.invoke() }) { Text("Menu") } }
            }
        }
        compose.onNodeWithText("Menu").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(AutomationTags.folderItem(1)).performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithTag("lava-menu-item:delete").performClick()
        compose.waitForIdle()
        assertEquals(listOf(1L), done)
        compose.onAllNodesWithTag("home-folder-pane").assertCountEquals(0)
        compose.onAllNodesWithTag("home-folder-pane-scrim").assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "w384dp-h832dp-mdpi")
    fun theMessageMakesWayForTheOpenCreateMenu() {
        val container = AppContainer(compose.activity.applicationContext)
        val folder = runBlocking { container.noteDao.insertFolder(FolderEntity(name = "Old")) }
        val library = container.viewModelFactory.libraryFactory(LibraryRoot.Home).create(LibraryViewModel::class.java)
        val workspace = container.viewModelFactory.create(WorkspaceViewModel::class.java)
        val store = ViewModelStore().apply { put("library", library); put("workspace", workspace) }
        try {
            compose.setContent {
                LavaNoteTheme(SettingsUiState()) {
                    HomeRoute(
                        onNavigateToCanvas = {}, windowClass = LavaWindowClass(LavaWindowWidthClass.COMPACT), viewModel = library,
                        pdfImportCoordinator = container.libraryPdfImportCoordinator, stagePdfImportPreview = { null },
                        workspaceViewModel = workspace, onNavigateToWorkspace = {},
                    )
                }
            }
            compose.waitUntil(10_000) { library.folders.value.any { it.id == folder } }
            compose.runOnUiThread { library.deleteFolder(library.folders.value.first { it.id == folder }) }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Undo").fetchSemanticsNodes().isNotEmpty() }

            compose.onNodeWithTag("library-create-more").performClick()
            compose.onNodeWithTag("library-create-action:import-pdf").assertIsDisplayed()
            compose.onAllNodesWithText("Undo").assertCountEquals(0)
            compose.onNodeWithTag("library-create-more").performClick()
            compose.onNodeWithText("Undo").assertIsDisplayed()

            // Trash has no create menu that could be in the way, also when it was left open.
            compose.onNodeWithTag("library-create-more").performClick()
            compose.onAllNodesWithText("Undo").assertCountEquals(0)
            compose.runOnUiThread { library.selectFolder(TRASH_FOLDER_ID) }
            compose.onNodeWithText("Undo").assertIsDisplayed()
        } finally {
            compose.runOnUiThread { store.clear() }
        }
    }
}
