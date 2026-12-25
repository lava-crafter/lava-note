// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelStore
import com.lavacrafter.notes.app.AppContainer
import com.lavacrafter.notes.app.AppNavigationChrome
import com.lavacrafter.notes.app.AppNavigator
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.app.TopLevel
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.LibraryContentMode
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.library.LibraryRoot
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** The real keyboard over the real home screen, in a window narrow enough for the bottom bar. */
class CompactSearchKeyboardDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun theLastResultScrollsAboveTheKeyboard() = withHome { lastNote ->
        openKeyboard()
        compose.onNodeWithTag("library-scope-title").assertDoesNotExist()
        val list = compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("library-content")))
        list.performScrollToKey(lastNote)
        // Scrolling to a key stops once the item shows; the end of the list is further.
        repeat(3) { list.performTouchInput { swipeUp() } }
        compose.waitForIdle()

        val bottom = compose.onNodeWithTag("library-entry:$lastNote").fetchSemanticsNode().let { it.positionInWindow.y + it.size.height }
        val keyboardTop = compose.runOnUiThread { compose.activity.window.decorView.height } - keyboardHeight()
        assertTrue("the keyboard is closed", keyboardVisible())
        assertTrue("the last result ends at $bottom, the keyboard starts at $keyboardTop", bottom <= keyboardTop)
    }

    @Test
    fun openingTheFolderDrawerClosesTheKeyboard() = withHome {
        openKeyboard()
        compose.onNodeWithTag(AutomationTags.homeToggleSidebar).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home-folder-drawer").assertIsDisplayed()
        compose.waitUntil(5_000) { !keyboardVisible() }
    }

    @Test
    fun swipingTheFolderDrawerInClosesTheKeyboard() = withHome {
        openKeyboard()
        compose.onNodeWithTag("library-content").performTouchInput { swipeRight(startX = width * .3f, endX = width * .95f) }
        compose.waitForIdle()
        compose.onNodeWithTag("home-folder-drawer").assertIsDisplayed()
        compose.waitUntil(5_000) { !keyboardVisible() }
    }

    private fun openKeyboard() {
        compose.onNodeWithTag("library-action-search").performClick()
        compose.waitUntil(5_000) { keyboardVisible() }
        compose.onNodeWithTag("library-search-input").performTextInput("Result")
        // The whole library is read first.
        compose.waitUntil(10_000) { compose.onAllNodes(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("library-content"))).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    private fun insets() = compose.runOnUiThread { ViewCompat.getRootWindowInsets(compose.activity.window.decorView) }

    private fun keyboardVisible() = insets()?.isVisible(WindowInsetsCompat.Type.ime()) == true

    private fun keyboardHeight() = insets()?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0

    /** [block] gets the key of the note that is listed last. */
    private fun withHome(block: (String) -> Unit) = runBlocking {
        assumeTrue("needs a narrow window", compose.activity.resources.configuration.screenWidthDp < 600)
        val container = AppContainer(compose.activity.applicationContext)
        val folder = container.noteDao.insertFolder(FolderEntity(name = "Keyboard ${System.nanoTime()}"))
        val ids = (1..20).map { container.noteDao.insertNote(NoteEntity(title = "Result %02d".format(it), folderId = folder)) }
        val store = ViewModelStore()
        val library = container.viewModelFactory.libraryFactory(LibraryRoot.Folder(folder)).create(LibraryViewModel::class.java)
        val workspace = container.viewModelFactory.create(WorkspaceViewModel::class.java)
        withContext(Dispatchers.Main) { store.put("library", library); store.put("workspace", workspace) }
        try {
            compose.setContent {
                LavaNoteTheme(SettingsUiState()) {
                    AppNavigationChrome(remember { AppNavigator(TopLevel.Home) }, LavaWindowClass.Compact) {
                        HomeRoute({}, LavaWindowClass.Compact, library, container.libraryPdfImportCoordinator,
                            container.noteContentRepository::stagePdfImportPreview, workspace, {}, initialFolderId = folder)
                    }
                }
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("library-scope-title").fetchSemanticsNodes().isNotEmpty() && library.notes.value.size == ids.size }
            compose.runOnUiThread { library.setContentMode(LibraryContentMode.DETAILS) }
            compose.waitUntil(5_000) { library.contentMode.value == LibraryContentMode.DETAILS }
            block("note:${ids.last()}")
        } finally {
            withContext(Dispatchers.Main) { store.clear() }
            container.noteDao.deleteNotesByIds(ids)
            container.noteDao.deleteFoldersByIds(listOf(folder))
        }
    }
}
