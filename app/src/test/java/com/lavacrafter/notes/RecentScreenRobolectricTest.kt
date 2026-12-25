// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelStore
import com.lavacrafter.notes.app.AppContainer
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.library.LibraryRoot
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import com.lavacrafter.notes.workspace.OpenNoteResult
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What recent has that the rest of the library has not, on the real library. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w800dp-h900dp-mdpi")
class RecentScreenRobolectricTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var container: AppContainer
    private lateinit var workspaces: WorkspaceViewModel
    private val store = ViewModelStore()
    private val opened = mutableListOf<Long>()
    private val shownInHome = mutableListOf<Pair<Long?, Long?>>()

    @Before
    fun setUp() {
        // The database is one for all test classes of a process.
        val context = compose.activity.applicationContext
        runBlocking(Dispatchers.IO) { AppDatabase.getDatabase(context).clearAllTables() }
        container = AppContainer(context)
    }

    @After
    fun tearDown() = compose.runOnUiThread { store.clear() }

    @Test
    fun anEmptyRecentOffersANewNoteAtTheTopLevel() {
        show(LibraryRoot.Recent)
        waitFor("library-create-fab")
        compose.onNodeWithText(compose.activity.getString(R.string.home_new_note)).performClick()
        compose.waitUntil(10_000) { opened.size == 1 }
        assertNull(runBlocking { container.noteDao.getNoteById(opened.single()) }?.folderId)
    }

    @Test
    fun recentMakesNotesAndImportsButHasNoPlaceForAFolder() {
        show(LibraryRoot.Recent)
        waitFor("library-create-more")
        compose.onNodeWithTag("library-create-more", useUnmergedTree = true).performClick()
        waitFor("library-create-action:new-note")
        compose.onAllNodesWithTag("library-create-action:import-pdf", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithTag("library-create-action:new-folder", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun aNoteCanBeShownInItsFolderFromRecentOnly() {
        val (folder, note) = noteInAFolder()
        show(LibraryRoot.Recent)
        waitFor("library-entry:note:$note")
        compose.onNodeWithTag("library-entry:note:$note").performTouchInput { longClick() }
        compose.onNodeWithTag("lava-menu-item:show-in-home", useUnmergedTree = true).performClick()
        compose.runOnIdle { assertEquals(listOf<Pair<Long?, Long?>>(folder to note), shownInHome) }
    }

    @Test
    fun homeOpensTheFolderOfTheNoteItIsAskedToShow() {
        val (folder, note) = noteInAFolder()
        val library = show(LibraryRoot.Home)
        waitFor("library-entry:folder:$folder")
        compose.runOnUiThread { library.showInFolder(folder, note) }
        waitFor("library-entry:note:$note")
        waitUntilIdle { library.noteToShow.value == null }
        assertEquals(folder, library.selectedFolderId.value)
    }

    /** The list of All Notes has the note too, much further down than its folder is long. */
    @Test
    fun aNoteIsBroughtIntoViewInItsFolderAlsoWhenTheListBeforeHadIt() {
        val (folder, note) = noteInAFolder()
        runBlocking { repeat(120) { container.noteDao.insertNote(NoteEntity(title = "A %03d".format(it), folderId = null)) } }
        runBlocking { repeat(40) { container.noteDao.insertNote(NoteEntity(title = "Z %03d".format(it), folderId = folder)) } }
        val library = show(LibraryRoot.Home)
        waitFor("library-create-fab")
        compose.runOnUiThread { library.selectFolder(null) }
        waitUntilIdle { library.notes.value.size == 161 }
        compose.waitForIdle()
        compose.runOnUiThread { library.showInFolder(folder, note) }
        waitUntilIdle { library.notes.value.size == 41 }
        waitFor("library-entry:note:$note")
        compose.onNodeWithTag("library-entry:note:$note").assertIsDisplayed()
    }

    @Test
    fun aSearchOnHomeDoesNotHideTheNoteItIsAskedToShow() {
        val note = runBlocking {
            container.noteDao.insertNote(NoteEntity(title = "A plan", folderId = null))
            container.noteDao.insertNote(NoteEntity(title = "Physics", folderId = null))
        }
        val library = show(LibraryRoot.Home)
        waitFor("library-entry:note:$note")
        compose.onNodeWithTag("library-action-search").performClick()
        compose.onNodeWithTag("library-search-input").performTextInput("plan")
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("library-entry:note:$note").fetchSemanticsNodes().isEmpty() }
        compose.runOnUiThread { library.showInFolder(null, note) }
        waitFor("library-entry:note:$note")
        compose.onAllNodesWithTag("library-search-input").assertCountEquals(0)
    }

    /** Its place among the results is not the one it has in the whole list. */
    @Test
    fun aNoteIsBroughtIntoViewAlsoWhenTheSearchOnHomeHadFoundIt() {
        val note = runBlocking {
            repeat(60) { container.noteDao.insertNote(NoteEntity(title = "A %03d".format(it), folderId = null)) }
            container.noteDao.insertNote(NoteEntity(title = "Physics", folderId = null))
        }
        val library = show(LibraryRoot.Home)
        waitFor("library-action-search")
        compose.onNodeWithTag("library-action-search").performClick()
        compose.onNodeWithTag("library-search-input").performTextInput("phys")
        waitFor("library-entry:note:$note")
        compose.runOnUiThread { library.showInFolder(null, note) }
        waitUntilIdle { library.noteToShow.value == null }
        compose.onAllNodesWithTag("library-search-input").assertCountEquals(0)
        compose.onNodeWithTag("library-entry:note:$note").assertIsDisplayed()
    }

    @Test
    fun aNewNoteThatCannotBeOpenedIsFirstOnRecent() {
        runBlocking { repeat(25) { container.appPreferences.recordNoteOpened(container.noteDao.insertNote(NoteEntity(title = "Old $it", folderId = null))) } }
        val library = show(LibraryRoot.Recent)
        waitFor("library-create-fab")
        compose.onNodeWithTag("library-create-fab", useUnmergedTree = true).performClick()
        compose.waitUntil(10_000) { opened.size == 1 }
        waitUntilIdle { library.notes.value.firstOrNull()?.id == opened.single() }
    }

    @Test
    fun aPinnedWorkspaceIsOnRecentAndNotOnHome() {
        val (_, note) = noteInAFolder()
        val library = show(LibraryRoot.Recent)
        runBlocking { assertEquals(OpenNoteResult.Opened, workspaces.openStandaloneNote(note)) }
        val id = workspaces.state.value.workspaceId
        compose.runOnUiThread { workspaces.setWorkspacePinned(id, true) }
        waitFor("workspace-card:${id.value}")

        compose.runOnUiThread { library.selectFolder(null) }
        waitUntilIdle { library.selectedFolderId.value == null }
        waitFor("library-entry:note:$note")
        compose.onAllNodesWithTag("workspace-card:${id.value}").assertCountEquals(0)
    }

    @Test
    fun theNoteOpenedLastIsLargeOnlyWhereItComesFirst() {
        val ids = runBlocking {
            (1..5).map { container.noteDao.insertNote(NoteEntity(title = "Note $it", folderId = null)) }.also { container.appPreferences.recordNoteOpened(it[2]) }
        }
        show(LibraryRoot.Recent)
        fun width(id: Long) = compose.onNodeWithTag("library-entry:note:$id").getUnclippedBoundsInRoot().let { it.right - it.left }
        waitFor("library-entry:note:${ids[2]}")
        assertTrue(width(ids[2]) > width(ids[0]) * 1.9f)

        compose.onNodeWithTag("library-action-sort").performClick()
        compose.onNodeWithTag("lava-menu-item:sort-name", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        ids.forEach { assertEquals(width(ids[0]).value, width(it).value, 1.01f) }
    }

    private fun noteInAFolder(): Pair<Long, Long> = runBlocking {
        val folder = container.noteDao.insertFolder(FolderEntity(name = "Physics"))
        folder to container.noteDao.insertNote(NoteEntity(title = "In a folder", folderId = folder))
    }

    /** For what is not on the screen: only the idle main thread takes in what the library read. */
    private fun waitUntilIdle(condition: () -> Boolean) = compose.waitUntil(10_000) { compose.waitForIdle(); condition() }

    private fun waitFor(tag: String) =
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    private fun show(root: LibraryRoot): LibraryViewModel {
        val library = container.viewModelFactory.libraryFactory(root).create(LibraryViewModel::class.java)
        workspaces = container.viewModelFactory.create(WorkspaceViewModel::class.java)
        store.put("library", library)
        store.put("workspace", workspaces)
        val recent = root == LibraryRoot.Recent
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                HomeRoute(
                    onNavigateToCanvas = {}, windowClass = LavaWindowClass(LavaWindowWidthClass.COMPACT), viewModel = library,
                    pdfImportCoordinator = container.libraryPdfImportCoordinator, stagePdfImportPreview = { null },
                    workspaceViewModel = workspaces, onNavigateToWorkspace = {}, showFolderPane = !recent, onOpenNewNote = { opened += it },
                    onShowInHome = if (recent) ({ folderId, noteId -> shownInHome += folderId to noteId }) else null,
                )
            }
        }
        return library
    }
}
