// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelStore
import com.lavacrafter.notes.HomeRoute
import com.lavacrafter.notes.LibraryViewModel
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.AppContainer
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.library.FolderAddResult
import com.lavacrafter.notes.library.LibraryRoot
import com.lavacrafter.notes.library.MAX_FOLDER_DEPTH
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import com.lavacrafter.notes.references.TargetPresentations
import com.lavacrafter.notes.tasks.domain.TaskDefaults
import com.lavacrafter.notes.tasks.editor.TaskEditValues
import com.lavacrafter.notes.tasks.domain.TaskTime
import com.lavacrafter.notes.tasks.editor.TaskEditorSession
import com.lavacrafter.notes.tasks.editor.TaskEditorUiState
import com.lavacrafter.notes.tasks.editor.ui.TaskEditorScreen
import com.lavacrafter.notes.workspace.ui.ExternalPdfPlacementAction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w800dp-h1000dp-mdpi")
class FolderPanelsRobolectricTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun text(id: Int, vararg args: Any) = compose.activity.getString(id, *args)
    private fun tag(tag: String) = compose.onNodeWithTag(tag)
    private fun assertNone(tag: String) = compose.onAllNodesWithTag(tag).assertCountEquals(0)

    // Edit panel

    private var form by mutableStateOf<FolderFormState?>(null)
    private val saved = mutableListOf<List<Any?>>()

    private fun showEditPanel() = compose.setContent {
        LavaNoteTheme(SettingsUiState()) {
            Box(Modifier.fillMaxSize()) {
                FolderEditPanel(form, onDismiss = { form = null }) {
                    saved += listOf(it.folderId, it.parentId, it.name, it.iconName, it.iconColor)
                    form = null
                }
            }
        }
    }

    @Test
    fun nameColourAndIconOfAFolderAreSavedTogether() {
        form = FolderFormState.edit(FolderEntity(5, "Physics", 2))
        showEditPanel()
        tag("folder-edit-done").assertIsNotEnabled()
        tag("folder-edit-color:#1976D2").assertIsSelected()
        tag("folder-edit-icon:folder").assertIsSelected()

        tag("folder-edit-name").performTextReplacement("x".repeat(31))
        tag("folder-edit-done").assertIsNotEnabled()
        tag("folder-edit-name").performTextReplacement("  ")
        tag("folder-edit-done").assertIsNotEnabled()
        tag("folder-edit-name").performTextReplacement("Optics")
        tag("folder-edit-color:#7B1FA2").performScrollTo().performClick()
        tag("folder-edit-icon:psychology").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(emptyList<Any>(), saved) }
        tag("folder-edit-done").performClick()

        compose.runOnIdle { assertEquals(listOf(listOf(5L, 2L, "Optics", "psychology", "#7B1FA2")), saved) }
        assertNone("folder-edit-panel")
    }

    @Test
    fun cancellingSavesNothingAndAColourOfItsOwnStays() {
        form = FolderFormState.edit(FolderEntity(5, "Physics", iconColor = "#ABCDEF"))
        showEditPanel()
        tag("folder-edit-color:#ABCDEF").assertIsSelected()
        tag("folder-edit-color:#43A047").performClick()
        compose.onNodeWithText(text(R.string.common_cancel)).performClick()
        assertNone("folder-edit-panel")
        compose.runOnIdle { assertEquals(emptyList<Any>(), saved) }

        // The next folder does not get what was chosen for the last one.
        compose.runOnIdle { form = FolderFormState.edit(FolderEntity(6, "Maths")) }
        assertNone("folder-edit-color:#ABCDEF")
        tag("folder-edit-color:#1976D2").assertIsSelected()
        tag("folder-edit-name").assertTextContains("Maths")
    }

    @Test
    fun aNewFolderStartsWithTheLookOfItsParentAndKeepsWhatWasTyped() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            LavaNoteTheme(SettingsUiState()) {
                var state by rememberSaveable(stateSaver = FolderFormState.Saver) {
                    mutableStateOf<FolderFormState?>(FolderFormState.new(FolderEntity(3, "Science", iconName = "science", iconColor = "#D32F2F")))
                }
                Box(Modifier.fillMaxSize()) { FolderEditPanel(state, { state = null }) { saved += listOf(it.parentId, it.name, it.iconName, it.iconColor) } }
            }
        }
        tag("folder-edit-done").assertIsNotEnabled()
        tag("folder-edit-name").performTextInput("Optics")
        tag("folder-edit-icon:star").performScrollTo().performClick()

        restoration.emulateSavedInstanceStateRestore()

        tag("folder-edit-done").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf(listOf(3L, "Optics", "star", "#D32F2F")), saved) }
    }

    @Test
    fun renamingStartsWithTheWholeNameSelected() {
        val names = mutableListOf<String>()
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                var state by rememberSaveable(stateSaver = NameFormState.Saver) { mutableStateOf<NameFormState?>(NameFormState("1", "Old name")) }
                Box(Modifier.fillMaxSize()) { NamePanel(state, "Rename note", { state = null }) { names += it; state = null } }
            }
        }
        tag("name-panel-name").performTextInput("New")
        compose.onNodeWithText(text(R.string.home_rename)).performClick()
        compose.runOnIdle { assertEquals(listOf("New"), names) }
    }

    // Picker

    private var folders by mutableStateOf(listOf(FolderEntity(1, "Root"), FolderEntity(2, "Second", 1), FolderEntity(3, "Third", 2), FolderEntity(4, "Other")))
    private val chosen = mutableListOf<Pair<String, Long?>>()

    private fun showPicker(
        current: FolderPlace?,
        allowed: FolderDestinations = FolderDestinations { true },
        create: CreateFolder? = null,
        setContent: (@androidx.compose.runtime.Composable () -> Unit) -> Unit = { compose.setContent { it() } },
    ) = setContent {
        LavaNoteTheme(SettingsUiState()) {
            FolderPickerDialog(
                folders = folders,
                actions = listOf(
                    FolderPickerAction("copy", "Copy here") { chosen += "copy" to it },
                    FolderPickerAction("move", "Move here", { it != current }) { chosen += "move" to it },
                ),
                onDismiss = {}, onCreateFolder = create, current = current, allowed = allowed,
            )
        }
    }

    @Test
    fun thePickerOpensAtTheCurrentPlaceWhereOnlyCopyingDoesSomething() {
        showPicker(FolderPlace(3))
        tag("folder-picker-folder:3").assertIsSelected()
        compose.onNodeWithText(text(R.string.home_current_place)).assertExists()
        tag("folder-picker-action:move").assertIsNotEnabled()
        tag("folder-picker-action:copy").assertIsEnabled()

        tag("folder-picker-folder:4").performClick()
        compose.runOnIdle { assertEquals(emptyList<Any>(), chosen) }
        tag("folder-picker-action:move").performClick()
        tag("folder-picker-root").performClick()
        tag("folder-picker-action:copy").performClick()
        compose.runOnIdle { assertEquals(listOf("move" to 4L, "copy" to null), chosen) }
    }

    @Test
    fun nothingIsChosenWithoutAPlaceAndTheSearchFindsCollapsedFolders() {
        showPicker(null)
        tag("folder-picker-action:move").assertIsNotEnabled()
        assertNone("folder-picker-folder:3")
        // Expanding does not choose.
        tag("folder-picker-toggle:1").performClick()
        tag("folder-picker-folder:2").assertExists()
        tag("folder-picker-action:move").assertIsNotEnabled()

        tag("folder-picker-search").performTextInput("thi")
        compose.onNodeWithText("Root / Second").assertExists()
        assertNone("folder-picker-folder:4")
        tag("folder-picker-folder:3").performClick()
        tag("folder-picker-action:move").performClick()
        compose.runOnIdle { assertEquals(listOf<Pair<String, Long?>>("move" to 3L), chosen) }
    }

    @Test
    fun placesThatAreNotAllowedCannotBeChosenButCanBeLookedInto() {
        showPicker(FolderPlace(null), allowed = folderDestinations(folders, emptyList(), folderId = 1))
        tag("folder-picker-folder:1").assertIsNotEnabled()
        tag("folder-picker-toggle:1").performClick()
        tag("folder-picker-folder:2").assertIsNotEnabled()
        tag("folder-picker-folder:4").assertIsEnabled()
    }

    @Test
    fun aFolderMadeInThePickerIsChosenThere() {
        val made = mutableListOf<Pair<String, Long?>>()
        val restoration = StateRestorationTester(compose)
        showPicker(FolderPlace(null), create = { name, parent ->
            made += name to parent
            folders = folders + FolderEntity(9, name, parent)
            FolderAddResult.Added(9)
        }, setContent = restoration::setContent)
        tag("folder-picker-folder:4").performClick()
        tag("folder-picker-new").performClick()
        tag("folder-picker-new-name").performTextInput("Inside")
        // The name would be lost.
        tag("folder-picker-action:copy").assertIsNotEnabled()

        restoration.emulateSavedInstanceStateRestore()

        tag("folder-picker-new-add").performClick()
        compose.waitForIdle()
        assertEquals(listOf<Pair<String, Long?>>("Inside" to 4L), made)
        assertNone("folder-picker-new-name")
        tag("folder-picker-folder:9").assertIsSelected()
        tag("folder-picker-action:move").performClick()
        compose.runOnIdle { assertEquals(listOf<Pair<String, Long?>>("move" to 9L), chosen) }
    }

    @Test
    @Config(qualifiers = "w800dp-h240dp-land-mdpi")
    fun theNameOfANewFolderIsInSightInALowWindow() {
        showPicker(FolderPlace(2), create = { _, _ -> error("not made") })
        tag("folder-picker-new").performClick()
        tag("folder-picker-new-name").assertIsDisplayed()
        tag("folder-picker-new-add").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w830dp-h384dp-land-mdpi")
    fun theKeyboardOfAPhoneInLandscapeLeavesTheFieldItsHeight() {
        showPicker(FolderPlace(2), create = { _, _ -> error("not made") })
        fun keyboard(height: Int) {
            val dialog = (tag("folder-picker-list").fetchSemanticsNode().root as androidx.compose.ui.platform.ViewRootForTest).view
            compose.runOnIdle {
                ViewCompat.dispatchApplyWindowInsets(
                    dialog.rootView,
                    WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, height)).build(),
                )
            }
            compose.waitForIdle()
        }
        fun height(tag: String) = tag(tag).getUnclippedBoundsInRoot().let { it.bottom - it.top }

        val search = height("folder-picker-search")
        keyboard(230)
        assertEquals("the search", search.value, height("folder-picker-search").value, 1f)
        keyboard(0)
        tag("folder-picker-new").performClick()
        val name = height("folder-picker-new-name")
        keyboard(230)
        assertEquals("the new folder's name", name.value, height("folder-picker-new-name").value, 1f)
        tag("folder-picker-new-add").assertIsDisplayed()
        assertNone("folder-picker-action:move")
        keyboard(0)
        tag("folder-picker-action:move").assertIsDisplayed()
    }

    @Test
    fun theNameOfANewFolderStaysInSightWhenItsPlaceIsCollapsed() {
        showPicker(FolderPlace(2), create = { _, _ -> error("not made") })
        tag("folder-picker-new").performClick()
        tag("folder-picker-toggle:1").performClick()
        assertNone("folder-picker-folder:2")
        tag("folder-picker-new-name").assertIsDisplayed()
    }

    @Test
    fun aFolderThatCannotBeMadeKeepsItsNameAndSaysWhy() {
        showPicker(FolderPlace(null), create = { _, _ -> FolderAddResult.TooDeep })
        tag("folder-picker-new").performClick()
        tag("folder-picker-new-name").performTextInput("Inside")
        tag("folder-picker-new-add").performClick()
        compose.onNodeWithText(text(R.string.home_folder_not_added, MAX_FOLDER_DEPTH), useUnmergedTree = true).assertExists()
        tag("folder-picker-new-name").assert(hasText("Inside", substring = true))
    }

    @Test
    fun noFolderIsOfferedBelowTheDeepestLevel() {
        folders = (1L..MAX_FOLDER_DEPTH).map { FolderEntity(it, "Level $it", (it - 1).takeIf { id -> id > 0 }) }
        showPicker(FolderPlace(MAX_FOLDER_DEPTH.toLong()), create = { _, _ -> error("too deep") })
        tag("folder-picker-folder:$MAX_FOLDER_DEPTH").assertIsSelected()
        tag("folder-picker-new").assertIsNotEnabled()
    }

    @Test
    fun noFolderIsOfferedWhereWhatIsMovedWouldNotFitInIt() {
        // Three levels are moved; at level 7 they just fit, in a new folder there they do not.
        folders = (1L..MAX_FOLDER_DEPTH).map { FolderEntity(it, "Level $it", (it - 1).takeIf { id -> id > 0 }) } +
            listOf(FolderEntity(20, "Moved"), FolderEntity(21, "Moved 2", 20), FolderEntity(22, "Moved 3", 21))
        val deepest = MAX_FOLDER_DEPTH - 3L
        showPicker(FolderPlace(deepest), folderDestinations(folders, emptyList(), folderId = 20), create = { _, _ -> error("does not fit") })
        tag("folder-picker-action:copy").assertIsEnabled()
        tag("folder-picker-new").assertIsNotEnabled()
        tag("folder-picker-folder:${deepest - 1}").performScrollTo().performClick()
        tag("folder-picker-new").assertIsEnabled()
    }

    @Test
    fun aNewFolderGoesHomeWhenTheSelectedOneIsGone() {
        val made = mutableListOf<Pair<String, Long?>>()
        showPicker(FolderPlace(4), create = { name, parent ->
            made += name to parent
            folders = folders + FolderEntity(9, name, parent)
            FolderAddResult.Added(9)
        })
        fun add(name: String) {
            tag("folder-picker-new-name").performTextInput(name)
            tag("folder-picker-new-add").performClick()
            compose.waitForIdle()
        }
        compose.runOnIdle { folders = folders.filterNot { it.id == 4L } }
        tag("folder-picker-new").performClick()
        add("First")
        // It can also go while the name is typed.
        tag("folder-picker-new").performClick()
        compose.runOnIdle { folders = folders.filterNot { it.id == 9L } }
        add("Second")
        assertEquals(listOf<Pair<String, Long?>>("First" to null, "Second" to null), made)
    }

    @Test
    fun noOtherPlaceIsChosenUntilTheNewFolderIsThere() {
        val result = CompletableDeferred<FolderAddResult>()
        showPicker(FolderPlace(null), create = { _, _ -> result.await() })
        tag("folder-picker-new").performClick()
        tag("folder-picker-new-name").performTextInput("Inside")
        tag("folder-picker-new-add").performClick()
        tag("folder-picker-folder:4").assertIsNotEnabled()
        tag("folder-picker-root").assertIsNotEnabled()

        // Made, but not yet among the folders.
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { result.complete(FolderAddResult.Added(9)) }
        compose.mainClock.advanceTimeBy(500)
        tag("folder-picker-folder:4").assertIsNotEnabled()
        tag("folder-picker-new-name").assertExists()
        compose.runOnUiThread { folders = folders + FolderEntity(9, "Inside") }
        compose.mainClock.advanceTimeBy(500)
        compose.mainClock.autoAdvance = true
        tag("folder-picker-folder:9").assertIsSelected()
        tag("folder-picker-folder:4").assertIsEnabled()
    }

    @Test
    fun aPickerDoesNotStartWithWhatWasChosenForSomethingElse() {
        var placed by mutableStateOf<Long?>(1)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            LavaNoteTheme(SettingsUiState()) {
                placed?.let { id ->
                    // Goes away with its screen, like one whose owner does not save that it is open.
                    DisposableEffect(Unit) { onDispose { placed = null } }
                    FolderPickerDialog(folders, listOf(FolderPickerAction("move", "Move here") {}), onDismiss = {}, onCreateFolder = null, placed = id)
                }
            }
        }
        tag("folder-picker-folder:4").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { placed = 2 }
        tag("folder-picker-folder:4").assertExists()
        tag("folder-picker-action:move").assertIsNotEnabled()
    }

    @Test
    fun thePickerForAnExternalPdfOutlivesItsScreen() {
        val placed = mutableListOf<Pair<Long, Long?>>()
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            LavaNoteTheme(SettingsUiState()) { ExternalPdfPlacementAction(42, folders, { note, folder -> placed += note to folder }, onDismiss = {}) }
        }
        compose.onNodeWithText(text(R.string.external_pdf_save_to_library)).performClick()
        tag("folder-picker-folder:4").performClick()
        restoration.emulateSavedInstanceStateRestore()
        tag("folder-picker-action:choose").performClick()
        compose.runOnIdle { assertEquals(listOf<Pair<Long, Long?>>(42L to 4L), placed) }
    }

    // In the task editor

    @Test
    fun aLinkedNoteGoesWhereThePickerShows() {
        val created = mutableListOf<Pair<String, Long?>>()
        val state = TaskEditorUiState(
            TaskEditorSession("session", creationId = "creation", value = TaskEditValues(title = "Title")), snapshot = TaskDefaults.snapshot(), loading = false,
        )
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                TaskEditorScreen(
                    state, emptyList(), folders, TargetPresentations(emptyList()), TaskTime(),
                    onEdit = {}, onRequestLeave = {}, onReloadLatest = {}, onDismissError = {}, onAddTarget = { _, _, _ -> }, onRemoveLink = {},
                    onCreateLinkedNote = { title, folder, _ -> created += title to folder }, onCreateFolder = { _, _ -> error("not made") },
                )
            }
        }
        fun open() {
            tag("task-editor-create-description").performScrollTo().performClick()
            compose.onNodeWithText(text(R.string.task_editor_note_title)).performTextInput("Note")
        }
        val create = compose.onNodeWithText(text(R.string.task_editor_create))
        open()
        tag("folder-picker-folder:4").performClick()
        tag("folder-picker-new").performClick()
        create.assertIsNotEnabled()
        compose.onNodeWithText(text(R.string.task_editor_cancel)).performClick()

        // The place is kept, the folder that was not made is not.
        open()
        assertNone("folder-picker-new-name")
        tag("folder-picker-folder:4").assertIsSelected()
        create.assertIsEnabled()
        compose.runOnIdle { folders = folders.filterNot { it.id == 4L } }
        create.assertIsNotEnabled()
        compose.onNodeWithText(text(R.string.task_editor_cancel)).performClick()

        open()
        tag("folder-picker-root").assertIsSelected()
        create.performClick()
        compose.runOnIdle { assertEquals(listOf<Pair<String, Long?>>("Note" to null), created) }
    }

    // On home

    @Test
    fun foldersAndNotesAreEditedMovedAndCopiedFromTheirMenus() = onHome { container, library ->
        val dao = container.noteDao
        fun menu(entry: String, action: String) {
            await { compose.onAllNodesWithTag("library-entry:$entry").fetchSemanticsNodes().isNotEmpty() }
            val node = compose.onNode(androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("library-entry:$entry")) and
                androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick), useUnmergedTree = true)
            node.performSemanticsAction(SemanticsActions.OnLongClick)
            tag("lava-menu-item:$action").performClick()
            compose.waitForIdle()
        }
        val (folder, target, note) = runBlocking {
            Triple(
                dao.insertFolder(FolderEntity(name = "Folder")),
                dao.insertFolder(FolderEntity(name = "Target")),
                dao.insertNote(NoteEntity(title = "Note", folderId = null)),
            )
        }
        menu("folder:$folder", "edit")
        tag("folder-edit-name").performTextReplacement("Edited")
        tag("folder-edit-icon:star").performScrollTo().performClick()
        tag("folder-edit-done").performClick()
        await { library.folders.value.any { it.id == folder && it.name == "Edited" && it.iconName == "star" } }
        compose.waitForIdle()

        menu("folder:$folder", "new-subfolder")
        tag("folder-edit-name").performTextInput("Below")
        tag("folder-edit-done").performClick()
        await { library.folders.value.any { it.name == "Below" } }
        library.folders.value.single { it.name == "Below" }.let { assertEquals(folder to "star", it.parentId to it.iconName) }

        menu("note:$note", "rename")
        tag("name-panel-name").performTextReplacement("Renamed")
        compose.onNodeWithText(text(R.string.home_rename)).performClick()
        await { runBlocking { dao.getNoteById(note) }?.title == "Renamed" }

        menu("note:$note", "move")
        tag("folder-picker-root").assertIsSelected()
        tag("folder-picker-folder:$target").performClick()
        tag("folder-picker-action:move").performClick()
        await { runBlocking { dao.getNoteById(note) }?.folderId == target }
        compose.runOnUiThread { library.selectFolder(target) }

        // Where the note is it can only be copied to.
        menu("note:$note", "move")
        tag("folder-picker-folder:$target").assertIsSelected()
        tag("folder-picker-action:move").assertIsNotEnabled()
        tag("folder-picker-action:copy").performClick()
        await { compose.onAllNodesWithText(text(R.string.home_note_copied)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(2, runBlocking { dao.getActiveNotesInFolders(listOf(target)) }.size)
        compose.runOnUiThread { library.selectFolder(com.lavacrafter.notes.library.HOME_FOLDER_ID) }

        menu("folder:$folder", "move")
        tag("folder-picker-folder:$folder").assertIsNotEnabled()
        tag("folder-picker-folder:$target").performClick()
        tag("folder-picker-action:move").performClick()
        await { runBlocking { dao.getFolderById(folder) }?.parentId == target }
        assertNull(runBlocking { dao.getFolderById(target) }?.parentId)
        compose.onAllNodesWithText(text(R.string.home_select_target_folder)).assertCountEquals(0)
    }

    /** What the library sends has to reach the main thread, which only runs while the screen settles. */
    private fun await(condition: () -> Boolean) = compose.waitUntil(10_000) {
        compose.waitForIdle()
        condition()
    }

    @Test
    fun aNoteIsRenamedAndMovedWhileAnotherPlaceIsOpen() = onHome { container, library ->
        val dao = container.noteDao
        val (folder, note) = runBlocking { dao.insertFolder(FolderEntity(name = "Folder")).let { it to dao.insertNote(NoteEntity(title = "Note", folderId = it)) } }
        fun openMenu(action: String) {
            compose.runOnUiThread { library.selectFolder(folder) }
            await { compose.onAllNodesWithTag("library-entry:note:$note").fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("library-entry:note:$note")) and
                androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick), useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.OnLongClick)
            tag("lava-menu-item:$action").performClick()
            compose.waitForIdle()
            // As after a restart, which opens the start of the library.
            compose.runOnUiThread { library.selectFolder(com.lavacrafter.notes.library.HOME_FOLDER_ID) }
            await { compose.onAllNodesWithTag("library-entry:note:$note").fetchSemanticsNodes().isEmpty() }
        }
        openMenu("rename")
        tag("name-panel-name").performTextReplacement("Renamed")
        compose.onNodeWithText(text(R.string.home_rename)).performClick()
        await { runBlocking { dao.getNoteById(note) }?.title == "Renamed" }

        openMenu("move")
        tag("folder-picker-folder:$folder").assertIsSelected()
        tag("folder-picker-root").performClick()
        tag("folder-picker-action:move").performClick()
        await { runBlocking { dao.getNoteById(note) }.let { it != null && it.folderId == null } }
        assertNone("folder-picker-list")
    }

    private fun onHome(test: (AppContainer, LibraryViewModel) -> Unit) {
        val container = AppContainer(compose.activity.applicationContext)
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
            test(container, library)
        } finally {
            compose.runOnUiThread { store.clear() }
        }
    }
}
