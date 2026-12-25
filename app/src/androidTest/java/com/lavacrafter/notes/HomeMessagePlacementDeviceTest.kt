// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import com.lavacrafter.notes.app.AppContainer
import com.lavacrafter.notes.app.AppNavigationChrome
import com.lavacrafter.notes.app.AppNavigator
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.app.TopLevel
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.library.LibraryRoot
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** On a phone the undo message, the create button, the selection bar and the navigation share the lower edge. */
class HomeMessagePlacementDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun theMessageCoversNoneOfTheControlsAtTheLowerEdge() = runBlocking {
        val container = AppContainer(compose.activity.applicationContext)
        val folder = container.noteDao.insertFolder(FolderEntity(name = "Placement ${System.nanoTime()}"))
        val ids = List(3) { container.noteDao.insertNote(NoteEntity(title = "Placement $it", folderId = folder)) }
        val store = ViewModelStore()
        val library = container.viewModelFactory.libraryFactory(LibraryRoot.Folder(folder)).create(LibraryViewModel::class.java)
        val workspace = container.viewModelFactory.create(WorkspaceViewModel::class.java)
        withContext(Dispatchers.Main) { store.put("library", library); store.put("workspace", workspace) }
        try {
            compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
            val navigator = AppNavigator(TopLevel.Home)
            compose.setContent {
                LavaNoteTheme(SettingsUiState()) {
                    AppNavigationChrome(navigator, LavaWindowClass.Compact) {
                        HomeRoute(
                            {}, LavaWindowClass.Compact, library, container.libraryPdfImportCoordinator,
                            container.noteContentRepository::stagePdfImportPreview, workspace, {}, initialFolderId = folder,
                        )
                    }
                }
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("library-entry:note:${ids[0]}").fetchSemanticsNodes().isNotEmpty() }
            val undo = compose.activity.getString(R.string.home_undo)
            val note = requireNotNull(container.noteDao.getNoteById(ids[0]))
            compose.runOnUiThread { library.deleteNote(note) }
            compose.waitUntil(5_000) { compose.onAllNodesWithText(undo).fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            compose.onNodeWithText(undo).assertIsDisplayed()
            assertApart("home-snackbars", "library-create-fab")
            assertApart("home-snackbars", AutomationTags.appNavBar)

            compose.onNodeWithTag("library-action-more").performClick()
            compose.onNodeWithTag("lava-menu-item:select-notes").performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("home-note-selection").assertIsDisplayed()
            assertApart("home-note-selection", AutomationTags.appNavBar)
            compose.onNodeWithText(undo).assertIsDisplayed()
            assertApart("home-snackbars", "home-note-selection")

            // Still in reach there, and it does what it says.
            compose.onNodeWithText(undo).performClick()
            compose.waitUntil(10_000) { runBlocking { container.noteDao.getNoteById(ids[0])?.deletedAt == null } }
        } finally {
            withContext(Dispatchers.Main) { store.clear() }
            container.noteDao.deleteNotesByIds(ids)
            container.noteDao.deleteFoldersByIds(listOf(folder))
        }
    }

    /** Of what can be seen: a snackbar has 12dp of empty space around it. */
    private fun bounds(tag: String): Rect {
        val bounds = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        return if (tag == "home-snackbars") bounds.deflate(12f * compose.activity.resources.displayMetrics.density) else bounds
    }

    private fun assertApart(first: String, second: String) {
        val a = bounds(first)
        val b = bounds(second)
        Log.i("HomePlacement", "$first=$a $second=$b")
        assertTrue("$first $a lies over $second $b", !a.overlaps(b))
    }
}
