// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.rememberSearchBarWithGapState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.lavacrafter.notes.app.AppContainer
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.HomeLanding
import com.lavacrafter.notes.data.LibraryContentMode
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.UiShapeProfile
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.library.LibraryBackNavigation
import com.lavacrafter.notes.library.RECENT_FOLDER_ID
import com.lavacrafter.notes.library.ui.LibraryContent
import com.lavacrafter.notes.library.ui.LibraryEntryKind
import com.lavacrafter.notes.library.ui.LibraryEntryUiModel
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import com.lavacrafter.notes.ui.design.component.LavaFabMenu
import com.lavacrafter.notes.ui.design.component.LavaFabMenuAction
import com.lavacrafter.notes.workspace.TabId
import com.lavacrafter.notes.workspace.WorkspaceId
import com.lavacrafter.notes.workspace.WorkspaceMetadata
import com.lavacrafter.notes.workspace.WorkspaceState
import com.lavacrafter.notes.workspace.WorkspaceTabState
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import androidx.compose.runtime.remember
import com.lavacrafter.notes.data.LibrarySort
import com.lavacrafter.notes.library.ui.LibraryTitleBar
import org.junit.Test

class HomeComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun emptyRuntimeWorkspaceIsNotPresented() {
        val emptyWorkspace = WorkspaceState(
            workspaceId = WorkspaceId("empty-runtime"),
            metadata = WorkspaceMetadata(name = "Empty runtime"),
        )

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Column {
                    HomeWorkspaceSection(
                        workspaces = listOf(emptyWorkspace),
                        compact = false,
                        onOpen = {},
                        onSetPinned = { _, _ -> },
                        onRename = {},
                        onDelete = {},
                    )
                }
            }
        }

        composeRule.onAllNodesWithText(composeRule.activity.getString(R.string.home_workspaces)).assertCountEquals(0)
        composeRule.onAllNodesWithTag(AutomationTags.workspaceCard(emptyWorkspace.workspaceId.value)).assertCountEquals(0)
    }

    @Test
    fun workspaceSectionRendersCallerSuppliedScopeWorkspacesAndKeepsThemOpenable() {
        val pinned = workspace("pinned", "Saved workspace", pinned = true)
        var opened: WorkspaceId? = null

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.requiredWidth(810.dp).height(332.dp)) {
                    Column {
                        HomeWorkspaceSection(
                            workspaces = listOf(pinned),
                            compact = true,
                            onOpen = { opened = it },
                            onSetPinned = { _, _ -> },
                            onRename = {},
                            onDelete = {},
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText("Saved workspace").performClick()
        composeRule.runOnIdle { assertEquals(pinned.workspaceId, opened) }
    }

    @Test
    fun compactWorkspaceSectionLeavesLibraryContentReachable() {
        val workspace = workspace("compact", "Compact workspace", pinned = true)
        val note = NoteEntity(id = 77L, title = "Seeded compact note", folderId = null)

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.requiredWidth(810.dp).height(332.dp)) {
                    Column(Modifier.fillMaxSize()) {
                        HomeWorkspaceSection(
                            workspaces = listOf(workspace),
                            compact = true,
                            onOpen = {},
                            onSetPinned = { _, _ -> },
                            onRename = {},
                            onDelete = {},
                        )
                        LibraryContent(
                            mode = LibraryContentMode.DETAILS,
                            entries = listOf(
                                LibraryEntryUiModel(
                                    id = "note:${note.id}",
                                    kind = LibraryEntryKind.NOTE,
                                    title = note.title,
                                    createdAt = note.createdAt,
                                    secondaryInfo = null,
                                    note = note,
                                    contextActions = emptyList(),
                                    onOpen = {},
                                ),
                            ),
                            modifier = Modifier.weight(1f).testTag("library-content"),
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("home-workspaces-compact").assertIsDisplayed()
        composeRule.onNodeWithTag(AutomationTags.workspaceCard(workspace.workspaceId.value)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_workspace_tab_count, 1)).assertIsDisplayed()
        composeRule.onNodeWithTag("library-entry:note:${note.id}").assertIsDisplayed()
    }

    private fun workspace(id: String, name: String, pinned: Boolean = false): WorkspaceState {
        val tabId = TabId("tab-$id")
        return WorkspaceState(
            workspaceId = WorkspaceId(id),
            metadata = WorkspaceMetadata(name = name, isPinned = pinned),
            tabs = mapOf(tabId to WorkspaceTabState(tabId = tabId, noteId = 1L, title = "Note $id")),
        )
    }

    @Test
    fun searchWithNoMatchesShowsTheSearchEmptyState() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                LibraryContent(
                    mode = LibraryContentMode.GRID,
                    entries = emptyList(),
                    isSearchResult = true,
                )
            }
        }

        composeRule.onNodeWithText(
            composeRule.activity.getString(R.string.home_library_search_empty_title),
        ).assertIsDisplayed()
    }

    @Test
    fun gridDetailsTransitionRetainsEntryActionWhenAnimationsAreDisabled() {
        val note = NoteEntity(title = "Transition note", folderId = null)
        var mode by mutableStateOf(LibraryContentMode.GRID)
        var openCount = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                LibraryContent(
                    mode = mode,
                    entries = listOf(
                        LibraryEntryUiModel(
                            id = "note:${note.id}",
                            kind = LibraryEntryKind.NOTE,
                            title = note.title,
                            createdAt = note.createdAt,
                            secondaryInfo = null,
                            note = note,
                            contextActions = emptyList(),
                            onOpen = { openCount++ },
                        ),
                    ),
                )
            }
        }

        composeRule.onNodeWithTag("library-entry:note:${note.id}").performClick()
        composeRule.runOnIdle { mode = LibraryContentMode.DETAILS }
        composeRule.onNodeWithTag("library-entry:note:${note.id}").performClick()

        composeRule.runOnIdle { assertEquals(2, openCount) }
    }

    @Test
    fun tappingTheCompactSearchOpensTheKeyboard() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.requiredWidth(360.dp).height(120.dp)) {
                    var searching by remember { mutableStateOf(false) }
                    LibraryTitleBar(
                        title = "Home",
                        queryState = rememberTextFieldState(),
                        searching = searching,
                        onSearchingChange = { searching = it },
                        searchPlaceholder = "Search notes",
                        onQueryChange = {},
                        mode = LibraryContentMode.GRID,
                        onModeChange = {},
                        sort = LibrarySort.NAME,
                        onSortChange = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag("library-action-search").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.runOnUiThread {
                ViewCompat.getRootWindowInsets(composeRule.activity.window.decorView)
                    ?.isVisible(WindowInsetsCompat.Type.ime()) == true
            }
        }
    }

    @Test
    fun routeFolderDeleteUsesDedicatedConfirmationWithoutGenericConfirmation() {
        val container = AppContainer(composeRule.activity.applicationContext)
        val folderName = "Route delete ${System.nanoTime() % 1_000_000}"
        val folderId = runBlocking {
            container.noteDao.insertFolder(FolderEntity(name = folderName))
        }
        val libraryViewModel = container.viewModelFactory.create(LibraryViewModel::class.java)
        val workspaceViewModel = container.viewModelFactory.create(WorkspaceViewModel::class.java)

        try {
            composeRule.setContent {
                LavaNoteTheme(SettingsUiState()) {
                    HomeRoute(
                        onNavigateToCanvas = {},
                        windowClass = LavaWindowClass.Compact,
                        viewModel = libraryViewModel,
                        pdfImportCoordinator = container.libraryPdfImportCoordinator,
                        stagePdfImportPreview = container.noteContentRepository::stagePdfImportPreview,
                        workspaceViewModel = workspaceViewModel,
                        onNavigateToWorkspace = {},
                    )
                }
            }
            composeRule.waitUntil(5_000) {
                composeRule.onAllNodesWithText(folderName).fetchSemanticsNodes().isNotEmpty()
            }

            composeRule.onNodeWithTag("library-entry:folder:$folderId").performTouchInput { longClick() }
            composeRule.onNodeWithTag("lava-menu-item:delete", useUnmergedTree = true).performClick()

            composeRule.onNodeWithText(
                composeRule.activity.getString(R.string.home_delete_folder_title, folderName),
            ).assertIsDisplayed()
            composeRule.onNodeWithText(
                composeRule.activity.getString(R.string.home_delete_folder_message),
            ).assertIsDisplayed()
            composeRule.onAllNodesWithText("Confirm action").assertCountEquals(0)
        } finally {
            runBlocking { container.noteDao.deleteFoldersByIds(listOf(folderId)) }
        }
    }

    @Test
    fun routeBackNavigatesToParentThenTheFolderOrigin() {
        val container = AppContainer(composeRule.activity.applicationContext)
        val originalLanding = runBlocking { container.appPreferences.homeLanding.first() }
        val suffix = System.nanoTime() % 1_000_000
        val rootFolderName = "Back root $suffix"
        val childFolderName = "Back child $suffix"
        val (rootFolderId, childFolderId) = runBlocking {
            container.appPreferences.setHomeLanding(HomeLanding.ALL_NOTES)
            val rootId = container.noteDao.insertFolder(FolderEntity(name = rootFolderName))
            val childId = container.noteDao.insertFolder(
                FolderEntity(name = childFolderName, parentId = rootId),
            )
            rootId to childId
        }
        val libraryViewModel = container.viewModelFactory.create(LibraryViewModel::class.java)
        val workspaceViewModel = container.viewModelFactory.create(WorkspaceViewModel::class.java)

        try {
            composeRule.setContent {
                LavaNoteTheme(SettingsUiState()) {
                    HomeRoute(
                        onNavigateToCanvas = {},
                        windowClass = LavaWindowClass.Compact,
                        viewModel = libraryViewModel,
                        pdfImportCoordinator = container.libraryPdfImportCoordinator,
                        stagePdfImportPreview = container.noteContentRepository::stagePdfImportPreview,
                        workspaceViewModel = workspaceViewModel,
                        onNavigateToWorkspace = {},
                    )
                }
            }
            composeRule.waitUntil(5_000) {
                libraryViewModel.homeBackNavigation.value == LibraryBackNavigation.Exit
            }
            composeRule.runOnIdle { libraryViewModel.selectFolder(childFolderId) }
            composeRule.waitUntil(5_000) {
                libraryViewModel.homeBackNavigation.value == LibraryBackNavigation.Select(rootFolderId)
            }

            composeRule.runOnIdle {
                composeRule.activity.onBackPressedDispatcher.onBackPressed()
            }
            composeRule.waitUntil(5_000) {
                libraryViewModel.selectedFolderId.value == rootFolderId &&
                    libraryViewModel.homeBackNavigation.value == LibraryBackNavigation.Select(null)
            }

            composeRule.runOnIdle {
                composeRule.activity.onBackPressedDispatcher.onBackPressed()
            }
            composeRule.waitUntil(5_000) {
                libraryViewModel.selectedFolderId.value == null &&
                    libraryViewModel.homeBackNavigation.value == LibraryBackNavigation.Exit
            }

            composeRule.runOnIdle {
                libraryViewModel.selectFolder(HOME_FOLDER_ID)
                libraryViewModel.selectFolder(rootFolderId)
            }
            composeRule.waitUntil(5_000) {
                libraryViewModel.homeBackNavigation.value == LibraryBackNavigation.Select(HOME_FOLDER_ID)
            }
            composeRule.runOnIdle {
                composeRule.activity.onBackPressedDispatcher.onBackPressed()
            }
            composeRule.waitUntil(5_000) {
                libraryViewModel.selectedFolderId.value == HOME_FOLDER_ID &&
                    libraryViewModel.homeBackNavigation.value == LibraryBackNavigation.Select(null)
            }
            composeRule.runOnIdle {
                composeRule.activity.onBackPressedDispatcher.onBackPressed()
            }
            composeRule.waitUntil(5_000) {
                libraryViewModel.selectedFolderId.value == null &&
                    libraryViewModel.homeBackNavigation.value == LibraryBackNavigation.Exit
            }

            composeRule.runOnIdle { libraryViewModel.selectFolder(RECENT_FOLDER_ID) }
            composeRule.waitUntil(5_000) {
                libraryViewModel.homeBackNavigation.value == LibraryBackNavigation.Select(null)
            }
            composeRule.runOnIdle {
                composeRule.activity.onBackPressedDispatcher.onBackPressed()
            }
            composeRule.waitUntil(5_000) { libraryViewModel.selectedFolderId.value == null }
        } finally {
            runBlocking {
                container.appPreferences.setHomeLanding(originalLanding)
                container.noteDao.deleteFoldersByIds(listOf(childFolderId, rootFolderId))
            }
        }
    }

    @Test
    fun expressiveFabMenuShowsThreeLabeledActionsAndCollapsesAfterSelection() {
        var expanded by mutableStateOf(false)
        var selectedAction: String? = null
        val actions = listOf(
            LavaFabMenuAction(
                id = "note",
                label = composeRule.activity.getString(R.string.home_new_note),
                icon = Icons.Default.Add,
                onClick = { selectedAction = "note" },
                modifier = Modifier.testTag("fab-action:note"),
            ),
            LavaFabMenuAction(
                id = "folder",
                label = composeRule.activity.getString(R.string.home_new_folder),
                icon = Icons.Default.Add,
                onClick = { selectedAction = "folder" },
                modifier = Modifier.testTag("fab-action:folder"),
            ),
            LavaFabMenuAction(
                id = "pdf",
                label = composeRule.activity.getString(R.string.home_import_pdf),
                icon = Icons.Default.Add,
                onClick = { selectedAction = "pdf" },
                modifier = Modifier.testTag("fab-action:pdf"),
            ),
        )

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    LavaFabMenu(
                        expanded = expanded,
                        onExpandedChange = { expanded = it },
                        actions = actions,
                        fabContentDescription = composeRule.activity.getString(R.string.home_create),
                        expandedStateDescription = composeRule.activity.getString(R.string.home_create_menu_expanded),
                        collapsedStateDescription = composeRule.activity.getString(R.string.home_create_menu_collapsed),
                        modifier = Modifier.align(Alignment.BottomEnd),
                        fabTestTag = "fab-toggle",
                    )
                }
            }
        }

        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.home_create)).assertIsDisplayed()
        composeRule.onNodeWithTag("fab-toggle").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("fab-action:note").assertIsDisplayed()
        composeRule.onNodeWithTag("fab-action:folder").assertIsDisplayed()
        composeRule.onNodeWithTag("fab-action:pdf").assertIsDisplayed()
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.home_new_note)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.home_new_folder)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.home_import_pdf)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_new_note)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_new_folder)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_import_pdf)).assertIsDisplayed()

        composeRule.onNodeWithTag("fab-action:note").performClick()
        composeRule.runOnIdle {
            assertEquals("note", selectedAction)
            assertEquals(false, expanded)
        }
        composeRule.onNodeWithTag("fab-action:note").assertIsNotDisplayed()
    }

    @Test
    fun expressiveFabMenuWorksWithSquareShapeProfile() {
        var expanded by mutableStateOf(false)
        var actionCount = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState(uiShapeProfile = UiShapeProfile.SQUARE)) {
                LavaFabMenu(
                    expanded = expanded,
                    onExpandedChange = { expanded = it },
                    actions = listOf(
                        LavaFabMenuAction("note", composeRule.activity.getString(R.string.home_new_note), Icons.Default.Add, { actionCount++ }),
                        LavaFabMenuAction("folder", composeRule.activity.getString(R.string.home_new_folder), Icons.Default.Add, {}),
                        LavaFabMenuAction("pdf", composeRule.activity.getString(R.string.home_import_pdf), Icons.Default.Add, {}),
                    ),
                    fabContentDescription = composeRule.activity.getString(R.string.home_create),
                    expandedStateDescription = composeRule.activity.getString(R.string.home_create_menu_expanded),
                    collapsedStateDescription = composeRule.activity.getString(R.string.home_create_menu_collapsed),
                    fabTestTag = "square-fab-toggle",
                )
            }
        }

        composeRule.onNodeWithTag("square-fab-toggle").performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_new_note)).performClick()
        composeRule.runOnIdle { assertEquals(1, actionCount) }
    }

}
