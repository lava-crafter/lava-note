// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.unit.dp
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelStore
import com.lavacrafter.notes.app.AppContainer
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.data.ThemeMode
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class HomeNoteSelectionDeviceTest {
    private val dark get() = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("taskTheme") == "dark"
    @org.junit.Before fun verifySystemFont() {
        com.lavacrafter.notes.prepareUiPhase2Orientation()
        com.lavacrafter.notes.assertUiPhase2Orientation()
        val expected = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("taskSystemFontScale")?.toFloatOrNull() ?: return
        assertEquals(expected, androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.fontScale, .01f)
    }
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun actualHomeSelectionMovesAndSoftDeletesWithoutOpeningNotes() = runBlocking {
        prepareUiPhase2Orientation()
        val container = AppContainer(compose.activity.applicationContext)
        val suffix = System.nanoTime().toString()
        val source = container.noteDao.insertFolder(FolderEntity(name = "Selection source $suffix"))
        val destinationName = "Selection destination $suffix"
        val destination = container.noteDao.insertFolder(FolderEntity(name = destinationName, iconName = "star", iconColor = "#E91E63"))
        val ids = listOf("First", "Second").map { name -> container.noteDao.insertNote(NoteEntity(title = "$name $suffix", folderId = source)) }
        val store = ViewModelStore()
        val library = container.viewModelFactory.libraryFactory(com.lavacrafter.notes.library.LibraryRoot.Folder(source))
            .create(LibraryViewModel::class.java)
        val workspace = container.viewModelFactory.create(WorkspaceViewModel::class.java)
        var opened = 0
        withContext(Dispatchers.Main) { store.put("library", library); store.put("workspace", workspace) }
        try {
            compose.setContent { LavaNoteTheme(SettingsUiState(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT)) {
                HomeRoute({ opened++ }, LavaWindowClass.Compact, library, container.libraryPdfImportCoordinator,
                    container.noteContentRepository::stagePdfImportPreview,
                    workspace, {}, initialFolderId = source)
            } }
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("library-entry:note:${ids[0]}").fetchSemanticsNodes().isNotEmpty() }
            enterSelection()
            compose.onNodeWithTag("home-select-all").performClick()
            assertSelected(ids)
            compose.runOnUiThread { library.setContentMode(LibraryContentMode.DETAILS) }
            compose.waitUntil(5_000) { library.contentMode.value == LibraryContentMode.DETAILS }
            assertSelected(ids)
            captureUiPhase2Screenshot("home-multi-selection-details")
            if (compose.onAllNodesWithTag("library-action-compact").fetchSemanticsNodes().isNotEmpty()) compose.onNodeWithTag("library-action-compact").performClick()
            else compose.onNodeWithTag("library-action-sort").performClick()
            compose.onNodeWithTag("lava-menu-item:sort-created").performClick()
            assertSelected(ids)
            androidx.test.espresso.Espresso.pressBack()
            compose.onNodeWithTag("home-note-selection").assertDoesNotExist()
            assertEquals(source, library.selectedFolderId.value)
            enterSelection()
            compose.onNodeWithTag("home-select-all").performClick()
            compose.onNodeWithTag("library-search-input").performTextInput("First")
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("home-note-selection").fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithTag("library-search-input").performTextClearance()
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("library-entry:note:${ids[1]}").fetchSemanticsNodes().isNotEmpty() }
            enterSelection()
            compose.onNodeWithTag("home-select-all").performClick()
            compose.runOnUiThread { library.selectFolder(destination) }
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("home-note-selection").fetchSemanticsNodes().isEmpty() }
            compose.runOnUiThread { library.selectFolder(source) }
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("library-entry:note:${ids[0]}").fetchSemanticsNodes().isNotEmpty() }
            enterSelection()
            compose.onNodeWithTag("home-select-all").performClick()
            compose.onNodeWithTag("home-selection-move").performClick()
            compose.onNodeWithTag("note-browser-search").performTextInput(destinationName)
            compose.onNodeWithTag("note-browser-search").performImeAction()
            androidx.test.uiautomator.UiDevice.getInstance(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()).waitForIdle(2_000)
            compose.onNodeWithTag("note-browser-list").performScrollToKey("folder:$destination")
            compose.onNodeWithTag("note-browser-select-folder:$destination").performScrollTo().assertIsDisplayed().performClick()
            compose.onNodeWithTag("note-browser-select-folder:$destination").assertIsDisplayed().assertIsSelected()
            captureUiPhase2Screenshot("home-move-target")
            assertTrue(ids.all { container.noteDao.getNoteById(it)?.folderId == source })
            compose.onNodeWithText(compose.activity.getString(R.string.common_confirm)).assertIsEnabled().performClick()
            compose.waitUntil(10_000) { runBlocking { ids.all { container.noteDao.getNoteById(it)?.folderId == destination } } }
            compose.onNodeWithTag("home-note-selection").assertDoesNotExist()
            compose.runOnUiThread { library.selectFolder(destination) }
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("library-entry:note:${ids[0]}").fetchSemanticsNodes().isNotEmpty() }
            enterSelection()
            compose.onNodeWithTag("home-select-all").performClick()
            compose.onNodeWithTag("home-selection-delete").performClick()
            compose.onNodeWithText(compose.activity.resources.getQuantityString(R.plurals.home_notes_trash_confirm, 2, 2)).assertIsDisplayed()
            compose.onNode(hasText(compose.activity.getString(R.string.common_cancel)) and hasAnyAncestor(isDialog())).performClick()
            assertSelected(ids)
            compose.onNodeWithTag("home-selection-delete").performClick()
            compose.onNode(hasText(compose.activity.getString(R.string.home_move_to_trash)) and hasClickAction()).performClick()
            compose.waitUntil(10_000) { runBlocking { ids.all { container.noteDao.getNoteById(it)?.deletedAt != null } } }
            assertTrue(ids.all { container.noteDao.getNoteById(it) != null })
            assertEquals(0, opened)
        } finally {
            withContext(Dispatchers.Main) { store.clear() }
            container.noteDao.deleteNotesByIds(ids)
            container.noteDao.deleteFoldersByIds(listOf(source, destination))
        }
    }

    /** The file picker answers at once; the folder shown changes while pages are chosen. */
    @Test fun aPdfGoesToTheFolderItWasPickedInAndIsHiddenWhileImporting() = runBlocking {
        val container = AppContainer(compose.activity.applicationContext)
        val suffix = System.nanoTime()
        val folder = container.noteDao.insertFolder(FolderEntity(name = "Import target $suffix"))
        val pagesMayFinish = kotlinx.coroutines.CompletableDeferred<Unit>()
        val coordinator = com.lavacrafter.notes.library.LibraryPdfImportCoordinator(
            store = container.libraryRepository,
            gateway = object : com.lavacrafter.notes.library.LibraryPdfImportGateway {
                override suspend fun activeBranchId(noteId: Long) = "main"
                override suspend fun importPdf(noteId: Long, branchId: String, sourceUri: android.net.Uri) = error("not used")
                override suspend fun importPdfPages(noteId: Long, branchId: String, preview: PdfImportPreview, sourcePageIndexes: List<Int>):
                    com.lavacrafter.notes.library.LibraryPdfImportResult {
                    pagesMayFinish.await()
                    return com.lavacrafter.notes.library.LibraryPdfImportResult(NotePreviewGenerationResult.Empty)
                }
            },
            displayNameForUri = { null },
        )
        val title = "Import $suffix"
        val picked = android.net.Uri.parse("content://documents/$suffix.pdf")
        val registry = object : androidx.activity.result.ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: androidx.activity.result.contract.ActivityResultContract<I, O>,
                input: I, options: androidx.core.app.ActivityOptionsCompat?) { dispatchResult(requestCode, listOf(picked)) }
        }
        val registryOwner = object : androidx.activity.result.ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        val store = ViewModelStore()
        val library = container.viewModelFactory.libraryFactory(com.lavacrafter.notes.library.LibraryRoot.Folder(folder)).create(LibraryViewModel::class.java)
        val workspace = container.viewModelFactory.create(WorkspaceViewModel::class.java)
        withContext(Dispatchers.Main) { store.put("library", library); store.put("workspace", workspace) }
        suspend fun imported() = container.noteDao.getAllNotesSnapshot().singleOrNull { it.title == title }
        try {
            compose.setContent { LavaNoteTheme(SettingsUiState()) {
                androidx.compose.runtime.CompositionLocalProvider(androidx.activity.compose.LocalActivityResultRegistryOwner provides registryOwner) {
                    HomeRoute({}, LavaWindowClass.Compact, library, coordinator, { uri ->
                        val file = java.io.File.createTempFile("pick", ".pdf", compose.activity.cacheDir)
                        PdfImportPreview(StagedAsset(file, "sha"), listOf(PdfSourcePageSize(600f, 800f)), uri, "$title.pdf")
                    }, workspace, {})
                }
            } }
            compose.onNodeWithTag("library-create-fab").performClick()
            compose.onNodeWithTag("library-create-action:import-pdf").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag(PDF_IMPORT_PREVIEW_IMPORT_TAG).fetchSemanticsNodes().isNotEmpty() }
            compose.runOnUiThread { library.selectFolder(com.lavacrafter.notes.library.HOME_FOLDER_ID) }
            compose.waitForIdle()
            compose.onNodeWithTag(PDF_IMPORT_PREVIEW_IMPORT_TAG).performClick()
            compose.waitUntil(10_000) { runBlocking { imported() } != null }
            assertEquals(folder, imported()!!.folderId)

            // Another library screen would not know this import; only the coordinator does.
            val id = imported()!!.id
            compose.runOnUiThread { library.selectFolder(folder) }
            compose.waitUntil(10_000) { library.notes.value.any { it.id == id } }
            compose.waitForIdle()
            compose.onNodeWithTag("library-entry:note:$id").assertDoesNotExist()
            pagesMayFinish.complete(Unit)
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("library-entry:note:$id").fetchSemanticsNodes().isNotEmpty() }
        } finally {
            pagesMayFinish.complete(Unit)
            withContext(Dispatchers.Main) { store.clear() }
            imported()?.let { container.noteDao.deleteNotesByIds(listOf(it.id)) }
            container.noteDao.deleteFoldersByIds(listOf(folder))
        }
    }

    @Test fun selectionCheckboxWorksInGridCompactDetailsAndWideDetails() {
        val width = androidx.compose.runtime.mutableStateOf(360)
        val mode = androidx.compose.runtime.mutableStateOf(LibraryContentMode.GRID)
        val selected = androidx.compose.runtime.mutableStateOf(false)
        compose.setContent { LavaNoteTheme(SettingsUiState(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT)) {
            com.lavacrafter.notes.library.ui.LibraryContent(mode.value, listOf(
                com.lavacrafter.notes.library.ui.LibraryEntryUiModel("note:1", com.lavacrafter.notes.library.ui.LibraryEntryKind.NOTE,
                    "Selection note", 1, null, note = NoteEntity(1, "Selection note", null), contextActions = emptyList(),
                    onOpen = { selected.value = !selected.value }, selected = selected.value),
            ), modifier = androidx.compose.ui.Modifier.wrapContentWidth(androidx.compose.ui.Alignment.Start, unbounded = true).requiredWidth(width.value.dp))
        } }
        listOf(360 to LibraryContentMode.GRID, 360 to LibraryContentMode.DETAILS, 810 to LibraryContentMode.DETAILS).forEach { (w, m) ->
            compose.runOnIdle { width.value = w; mode.value = m; selected.value = false }
            compose.onNodeWithTag("library-select:note:1", useUnmergedTree = true).performClick().assertIsOn()
        }
    }

    private fun assertSelected(ids: List<Long>) {
        ids.forEach { id ->
            compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("library-content"))).performScrollToKey("note:$id")
            compose.onNodeWithTag("library-select:note:$id", useUnmergedTree = true).assertIsDisplayed().assertIsOn()
        }
    }

    private fun enterSelection() {
        if (compose.onAllNodesWithTag("home-select-notes").fetchSemanticsNodes().isNotEmpty()) compose.onNodeWithTag("home-select-notes").performClick()
        else {
            compose.onNodeWithTag("library-action-compact").performClick()
            compose.onNodeWithTag("lava-menu-item:select-notes").performClick()
        }
    }
}
