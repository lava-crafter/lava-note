// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.ViewModelStore
import com.lavacrafter.notes.app.AppContainer
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.library.LibraryRoot
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w384dp-h832dp-mdpi")
class CreateNoteRobolectricTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun theCreateButtonMakesNoSecondNoteUntilTheFirstIsOpen() {
        val container = AppContainer(compose.activity.applicationContext)
        val library = container.viewModelFactory.libraryFactory(LibraryRoot.Home).create(LibraryViewModel::class.java)
        val workspace = container.viewModelFactory.create(WorkspaceViewModel::class.java)
        val store = ViewModelStore().apply { put("library", library); put("workspace", workspace) }
        val opening = mutableListOf<Long>()
        val opened = CompletableDeferred<Unit>()
        try {
            compose.setContent {
                LavaNoteTheme(SettingsUiState()) {
                    HomeRoute(
                        onNavigateToCanvas = {},
                        windowClass = LavaWindowClass(LavaWindowWidthClass.COMPACT),
                        viewModel = library,
                        pdfImportCoordinator = container.libraryPdfImportCoordinator,
                        stagePdfImportPreview = { null },
                        workspaceViewModel = workspace,
                        onNavigateToWorkspace = {},
                        onOpenNewNote = { opening += it; opened.await() },
                    )
                }
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("library-create-fab", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            fun tapCreate() = compose.onNodeWithTag("library-create-fab", useUnmergedTree = true).performClick()

            tapCreate()
            compose.waitUntil(10_000) { opening.size == 1 }
            tapCreate()
            compose.waitForIdle()
            Thread.sleep(500)
            compose.waitForIdle()
            assertEquals("a second note while the first is opening", 1, opening.size)

            // Once that is over, the button works again.
            opened.complete(Unit)
            compose.waitForIdle()
            tapCreate()
            compose.waitUntil(10_000) { opening.size == 2 }
        } finally {
            compose.runOnUiThread { store.clear() }
        }
    }

    @Test
    @Config(qualifiers = "w700dp-h832dp-mdpi")
    fun turningTheDeviceKeepsWhatWasTypedAndTheListEndsAboveTheButtons() {
        val container = AppContainer(compose.activity.applicationContext)
        val folder = runBlocking {
            container.noteDao.insertFolder(FolderEntity(name = "Full")).also { id ->
                repeat(40) { container.noteDao.insertNote(NoteEntity(title = "Note %02d".format(it), folderId = id)) }
            }
        }
        val library = container.viewModelFactory.libraryFactory(LibraryRoot.Folder(folder)).create(LibraryViewModel::class.java)
        val workspace = container.viewModelFactory.create(WorkspaceViewModel::class.java)
        val store = ViewModelStore().apply { put("library", library); put("workspace", workspace) }
        var width by mutableStateOf(LavaWindowWidthClass.COMPACT)
        val opening = mutableListOf<Long>()
        val opened = CompletableDeferred<Unit>()
        try {
            compose.setContent {
                LavaNoteTheme(SettingsUiState()) {
                    HomeRoute(
                        onNavigateToCanvas = {}, windowClass = LavaWindowClass(width), viewModel = library,
                        pdfImportCoordinator = container.libraryPdfImportCoordinator, stagePdfImportPreview = { null },
                        workspaceViewModel = workspace, onNavigateToWorkspace = {}, initialFolderId = folder,
                        onOpenNewNote = { opening += it; opened.await() },
                    )
                }
            }
            compose.waitUntil(10_000) { library.notes.value.size == 40 }
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("library-create-fab", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            repeat(12) { compose.onNodeWithTag("library-content").performTouchInput { swipeUp() }; compose.waitForIdle() }
            val lowest = compose.onAllNodes(SemanticsMatcher("a note") { node ->
                node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("library-entry:note:") == true
            }).fetchSemanticsNodes().maxOf { it.boundsInRoot.bottom }
            val buttons = compose.onNodeWithTag("library-create-more", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue("the last note ends at $lowest, the buttons start at ${buttons.top}", lowest <= buttons.top)

            compose.onNodeWithTag("library-create-more", useUnmergedTree = true).performClick()
            compose.onNodeWithTag("library-create-action:new-note").performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("new-note-name").performTextInput("Lecture 3")
            compose.runOnIdle { width = LavaWindowWidthClass.MEDIUM }
            compose.onNodeWithText("Lecture 3").assertExists()

            // While another note is being made this one waits, with what was typed.
            compose.runOnIdle { width = LavaWindowWidthClass.COMPACT }
            compose.onNodeWithTag("library-create-fab", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
            compose.waitUntil(10_000) { opening.size == 1 }
            compose.onNodeWithTag("new-note-create").assertIsNotEnabled()
            compose.onNodeWithText("Lecture 3").assertExists()
            opened.complete(Unit)
            compose.waitForIdle()
            compose.onNodeWithTag("new-note-create").assertIsEnabled().performClick()
            compose.waitUntil(10_000) { opening.size == 2 }
            compose.waitForIdle()
            compose.onAllNodesWithTag("new-note-create").assertCountEquals(0)
            assertEquals("Lecture 3", runBlocking { container.noteDao.getNoteById(opening.last()) }?.title)
        } finally {
            compose.runOnUiThread { store.clear() }
        }
    }

    /** The message would be behind the panel, and what was typed must not be lost with it. */
    @Test
    fun aNoteThatCannotBeMadeLeavesTheMessageInSightAndTheFormForNextTime() = failThenMakeElsewhere(chooseFolder = true)

    @Test
    fun aFolderThatWasNotChosenIsThatOfTheScreenAlsoNextTime() = failThenMakeElsewhere(chooseFolder = false)

    private fun failThenMakeElsewhere(chooseFolder: Boolean) {
        val context = compose.activity.applicationContext
        val container = AppContainer(context)
        val library = container.viewModelFactory.libraryFactory(LibraryRoot.Home).create(LibraryViewModel::class.java)
        val workspace = container.viewModelFactory.create(WorkspaceViewModel::class.java)
        val store = ViewModelStore().apply { put("library", library); put("workspace", workspace) }
        val opening = mutableListOf<Long>()
        val physics = runBlocking { container.noteDao.insertFolder(FolderEntity(name = "Physics")) }
        val other = runBlocking { container.noteDao.insertFolder(FolderEntity(name = "Other")) }
        // A file where the directory of the notes should be: nothing can be written there.
        val root = java.io.File(context.filesDir, "notes")
        root.deleteRecursively()
        root.writeText("in the way")
        fun openForm() {
            compose.onNodeWithTag("library-create-more", useUnmergedTree = true).performClick()
            compose.onNodeWithTag("library-create-action:new-note").performClick()
            compose.waitForIdle()
        }
        try {
            compose.setContent {
                LavaNoteTheme(SettingsUiState()) {
                    HomeRoute(
                        onNavigateToCanvas = {}, windowClass = LavaWindowClass(LavaWindowWidthClass.COMPACT), viewModel = library,
                        pdfImportCoordinator = container.libraryPdfImportCoordinator, stagePdfImportPreview = { null },
                        workspaceViewModel = workspace, onNavigateToWorkspace = {}, onOpenNewNote = { opening += it },
                    )
                }
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("library-create-more", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            openForm()
            compose.onNodeWithTag("new-note-name").performTextInput("Lecture 3")
            if (chooseFolder) {
                compose.onNodeWithTag("new-note-folder").performClick()
                compose.onNodeWithTag("note-browser-select-folder:$physics").performClick()
                compose.onNodeWithText(compose.activity.getString(R.string.common_confirm)).performClick()
            }
            compose.waitForIdle()
            compose.onNodeWithTag("new-note-create").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("new-note-create").fetchSemanticsNodes().isEmpty() }
            assertEquals(emptyList<Long>(), opening)

            root.delete()
            compose.waitUntil(10_000) { library.folders.value.any { it.id == other } }
            compose.runOnUiThread { library.selectFolder(other) }
            compose.waitForIdle()
            openForm()
            compose.onNodeWithText("Lecture 3").assertExists()
            compose.onNodeWithTag("new-note-create").performClick()
            compose.waitUntil(10_000) { opening.size == 1 }
            compose.waitForIdle()
            assertEquals(if (chooseFolder) physics else other, runBlocking { container.noteDao.getNoteById(opening.single()) }?.folderId)
            openForm()
            compose.onNodeWithTag("new-note-name").assert(hasText("Lecture 3").not())
        } finally {
            root.takeIf { it.isFile }?.delete()
            compose.runOnUiThread { store.clear() }
        }
    }
}
