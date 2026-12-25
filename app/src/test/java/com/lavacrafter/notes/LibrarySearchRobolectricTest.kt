// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelStore
import com.lavacrafter.notes.app.AppContainer
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.library.LibraryRoot
import com.lavacrafter.notes.library.TRASH_FOLDER_ID
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Searching the library from its different places, and Trash, on a phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w384dp-h832dp-mdpi")
class LibrarySearchRobolectricTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var container: AppContainer
    private lateinit var view: View
    private val store = ViewModelStore()
    private val shownInHome = mutableListOf<Pair<Long?, Long?>>()
    private var physics = 0L
    private var waves = 0L
    private var inWaves = 0L
    private var atTop = 0L
    private var deleted = 0L

    @Before
    fun setUp() {
        // The database is one for all test classes of a process.
        val context = compose.activity.applicationContext
        runBlocking(Dispatchers.IO) { AppDatabase.getDatabase(context).clearAllTables() }
        container = AppContainer(context)
        runBlocking {
            val dao = container.noteDao
            physics = dao.insertFolder(FolderEntity(name = "Physics"))
            waves = dao.insertFolder(FolderEntity(name = "Wave lectures", parentId = physics))
            inWaves = dao.insertNote(NoteEntity(title = "Wave equation", folderId = waves))
            atTop = dao.insertNote(NoteEntity(title = "Wave at the top", folderId = null))
            deleted = dao.insertNote(NoteEntity(title = "Wave deleted", folderId = null, deletedAt = System.currentTimeMillis()))
        }
    }

    @After
    fun tearDown() = compose.runOnUiThread { store.clear() }

    @Test
    fun homeFindsWhatIsInFoldersAndTellsWhere() {
        show(LibraryRoot.Home)
        search("wave")
        waitFor("library-entry:note:$inWaves")
        listOf("folder:$waves", "note:$atTop").forEach { compose.onAllNodesWithTag("library-entry:$it").assertCountEquals(1) }
        compose.onAllNodesWithTag("library-entry:note:$deleted").assertCountEquals(0)
        compose.onAllNodesWithTag("library-entry-path:note:$inWaves", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithTag("library-search-here").assertCountEquals(0)
    }

    @Test
    fun aFolderCanBeSearchedAloneAlsoFromAnEmptyResultAndAboveTheKeyboard() {
        val library = show(LibraryRoot.Folder(waves))
        search("top")
        waitFor("library-entry:note:$atTop")
        ViewCompat.dispatchApplyWindowInsets(
            view.rootView, WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 450)).build(),
        )
        compose.waitForIdle()
        compose.onNodeWithTag("library-search-here").assertIsDisplayed().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("library-entry:note:$atTop").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("library-search-all").assertIsDisplayed()
        compose.onNodeWithTag("library-search-input").performTextReplacement("wave")
        waitFor("library-entry:note:$inWaves")
        compose.onAllNodesWithTag("library-entry:note:$atTop").assertCountEquals(0)

        // The next search starts with the whole library.
        compose.onNodeWithTag("library-search-close").performClick()
        compose.waitForIdle()
        assertEquals(false, library.searchesHere.value)
    }

    @Test
    fun allMeansTheResultsAndAnotherScopeDropsTheSelection() {
        val library = show(LibraryRoot.Folder(waves))
        search("wave")
        waitFor("library-entry:note:$atTop")
        compose.runOnUiThread { library.startNoteSelection() }
        waitFor("home-select-all")
        compose.onNodeWithTag("home-select-all").performClick()
        compose.runOnIdle { assertEquals(setOf(inWaves, atTop), library.noteSelection.value.noteIds) }
        compose.onNodeWithTag("library-search-here").performClick()
        compose.waitUntil(10_000) { !library.noteSelection.value.active }
    }

    @Test
    fun recentFindsWhatItDoesNotListAndOpensFoldersOnHome() {
        runBlocking { repeat(25) { container.noteDao.insertNote(NoteEntity(title = "Newer $it", folderId = null, createdAt = Long.MAX_VALUE - it)) } }
        show(LibraryRoot.Recent)
        waitFor("library-action-search")
        compose.onAllNodesWithTag("library-entry:note:$inWaves").assertCountEquals(0)
        search("wave")
        waitFor("library-entry:note:$inWaves")
        compose.onNodeWithTag("library-entry:folder:$waves").performClick()
        compose.runOnIdle { assertEquals(listOf<Pair<Long?, Long?>>(waves to null), shownInHome) }
    }

    /** The place stays the same, so only the tap itself can end the search. */
    @Test
    fun theOpenFolderAsAResultEndsTheSearch() {
        show(LibraryRoot.Folder(waves))
        search("wave")
        waitFor("library-entry:folder:$waves")
        compose.onNodeWithTag("library-entry:folder:$waves").performClick()
        waitFor("library-action-search")
        compose.onAllNodesWithTag("library-entry:note:$inWaves").assertCountEquals(1)
        compose.onAllNodesWithTag("library-entry:note:$atTop").assertCountEquals(0)
    }

    @Test
    fun trashIsSearchedAsAWholeAndAlone() {
        val inFolder = runBlocking {
            val folder = container.noteDao.insertFolder(FolderEntity(name = "Old", deletedAt = 5L))
            container.noteDao.insertNote(NoteEntity(title = "Wave in a deleted folder", folderId = folder, deletedAt = 5L))
        }
        val library = show(LibraryRoot.Home)
        waitFor("library-action-search")
        compose.runOnUiThread { library.selectFolder(TRASH_FOLDER_ID) }
        waitFor("library-entry:note:$deleted")
        search("wave")
        waitFor("library-entry:note:$inFolder")
        compose.onAllNodesWithTag("library-entry:note:$deleted").assertCountEquals(1)
        compose.onAllNodesWithTag("library-entry:note:$atTop").assertCountEquals(0)
    }

    @Test
    fun trashShowsTheDaysLeftAndRestoresAtOnce() {
        val day = 24L * 60 * 60 * 1000
        val folder = runBlocking { container.noteDao.insertFolder(FolderEntity(name = "Old folder", deletedAt = System.currentTimeMillis() - 30 * day)) }
        val inOldFolder = runBlocking { container.noteDao.insertNote(NoteEntity(title = "Inside", folderId = folder, deletedAt = 5L)) }
        val library = show(LibraryRoot.Home)
        waitFor("library-action-search")
        compose.runOnUiThread { library.selectFolder(TRASH_FOLDER_ID) }
        waitFor("library-entry:note:$deleted")
        val resources = compose.activity.resources
        compose.onNodeWithText(resources.getQuantityString(R.plurals.home_trash_days_left, 7, 7), useUnmergedTree = true).assertExists()
        compose.onNodeWithText(resources.getString(R.string.home_trash_deleted_soon), useUnmergedTree = true).assertExists()
        compose.onNodeWithText(resources.getString(R.string.home_trash_retention_notice)).assertExists()

        // The path in the title bar leads back up.
        compose.onNodeWithText("Old folder").performClick()
        waitFor("library-entry:note:$inOldFolder")
        compose.onNodeWithTag("library-scope-title").assertTextEquals("Old folder")
        compose.onNode(hasText(resources.getString(R.string.home_trash)) and hasAnyAncestor(hasTestTag("library-path"))).performClick()
        waitFor("library-entry:note:$deleted")

        compose.onNodeWithTag("library-entry:note:$deleted").performClick()
        compose.onNodeWithTag("lava-menu-item:restore", useUnmergedTree = true).performClick()
        val message = resources.getString(R.string.home_restored_to, resources.getString(R.string.home_folder))
        compose.waitUntil(10_000) { compose.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(null, runBlocking { container.noteDao.getNoteById(deleted) }?.deletedAt)
    }

    private fun search(text: String) {
        waitFor("library-action-search")
        compose.onNodeWithTag("library-action-search").performClick()
        compose.onNodeWithTag("library-search-input").performTextInput(text)
    }

    private fun waitFor(tag: String) =
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    private fun show(root: LibraryRoot): LibraryViewModel {
        val library = container.viewModelFactory.libraryFactory(root).create(LibraryViewModel::class.java)
        val workspaces = container.viewModelFactory.create(WorkspaceViewModel::class.java)
        store.put("library", library)
        store.put("workspace", workspaces)
        val recent = root == LibraryRoot.Recent
        compose.setContent {
            view = LocalView.current
            LavaNoteTheme(SettingsUiState()) {
                HomeRoute(
                    onNavigateToCanvas = {}, windowClass = LavaWindowClass(LavaWindowWidthClass.COMPACT), viewModel = library,
                    pdfImportCoordinator = container.libraryPdfImportCoordinator, stagePdfImportPreview = { null },
                    workspaceViewModel = workspaces, onNavigateToWorkspace = {}, showFolderPane = !recent,
                    onShowInHome = if (recent) ({ folderId, noteId -> shownInHome += folderId to noteId }) else null,
                )
            }
        }
        return library
    }
}
