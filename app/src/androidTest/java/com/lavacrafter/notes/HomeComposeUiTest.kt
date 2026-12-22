// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.rememberSearchBarWithGapState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.app.AppContainer
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.HomeLanding
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.UiShapeProfile
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.data.LibraryContentMode
import com.lavacrafter.notes.data.ThemeMode
import com.lavacrafter.notes.library.ui.LibraryContent
import com.lavacrafter.notes.library.LibraryBackNavigation
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.library.RECENT_FOLDER_ID
import com.lavacrafter.notes.library.ui.LibraryEntryKind
import com.lavacrafter.notes.library.ui.LibraryEntryUiModel
import com.lavacrafter.notes.library.ui.LibrarySort
import com.lavacrafter.notes.library.ui.LibraryTopBar
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.ui.design.component.LavaFabMenu
import com.lavacrafter.notes.ui.design.component.LavaFabMenuAction
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import com.lavacrafter.notes.workspace.WorkspaceId
import com.lavacrafter.notes.workspace.WorkspaceMetadata
import com.lavacrafter.notes.workspace.WorkspaceState
import com.lavacrafter.notes.workspace.WorkspaceTabState
import com.lavacrafter.notes.workspace.TabId
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HomeComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun topMenuDismissesOutsideAndBackWithoutMovingSearch() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize().testTag("phase1-menu-host")) {
                    Box(Modifier.width(320.dp)) {
                        LibraryTopBar(rememberTextFieldState(), rememberSearchBarWithGapState(), "Search notes",
                            {}, LibraryContentMode.GRID, {}, LibrarySort.NAME, {}, LavaWindowWidthClass.COMPACT)
                    }
                }
            }
        }
        val search = composeRule.onNodeWithTag("library-search-input").getUnclippedBoundsInRoot()
        composeRule.onNodeWithTag("library-action-compact").performClick()
        composeRule.onNodeWithTag("library-menu-compact").assertIsDisplayed()
        captureUiPhase1Screenshot("home-compact-menu")
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        device.click(device.displayWidth / 2, device.displayHeight * 4 / 5)
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("library-menu-compact").assertCountEquals(0)
        composeRule.onNodeWithTag("library-action-compact").performClick()
        Espresso.pressBack()
        composeRule.onAllNodesWithTag("library-menu-compact").assertCountEquals(0)
        assertEquals(search, composeRule.onNodeWithTag("library-search-input").getUnclippedBoundsInRoot())
    }

    @Test
    fun largeFontTopMenuKeepsAllChoicesReachable() {
        var sort by mutableStateOf(LibrarySort.NAME)
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.8f)) {
                LavaNoteTheme(SettingsUiState(themeMode = ThemeMode.DARK)) {
                    Box(Modifier.width(320.dp)) {
                        LibraryTopBar(rememberTextFieldState(), rememberSearchBarWithGapState(), "Search notes",
                            {}, LibraryContentMode.GRID, {}, sort, { sort = it }, LavaWindowWidthClass.COMPACT)
                    }
                }
            }
        }
        composeRule.onNodeWithTag("library-action-compact").performClick()
        listOf("view-grid", "view-details", "sort-name", "sort-created").forEach {
            composeRule.onNodeWithTag("lava-menu-item:$it").assertIsDisplayed()
        }
        captureUiPhase1Screenshot("home-large-font-menu")
        composeRule.onNodeWithTag("lava-menu-item:sort-created").performClick()
        composeRule.runOnIdle { assertEquals(LibrarySort.CREATED, sort) }
        composeRule.onAllNodesWithTag("library-menu-compact").assertCountEquals(0)
    }

    @Test
    fun recentlyOpenedSortIsOfferedOnlyWhenRequested() {
        var sort by mutableStateOf(LibrarySort.RECENTLY_OPENED)
        var showRecentlyOpened by mutableStateOf(true)
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.width(320.dp)) {
                    LibraryTopBar(rememberTextFieldState(), rememberSearchBarWithGapState(), "Search recent notes",
                        {}, LibraryContentMode.GRID, {}, sort, { sort = it }, LavaWindowWidthClass.COMPACT,
                        showRecentlyOpenedSort = showRecentlyOpened)
                }
            }
        }
        composeRule.onNodeWithTag("library-action-compact").performClick()
        composeRule.onNodeWithTag("lava-menu-item:sort-recent-opened").assertIsDisplayed().assertIsSelected()
        composeRule.onNodeWithTag("lava-menu-item:sort-name").assertIsNotSelected().performClick()
        composeRule.runOnIdle { assertEquals(LibrarySort.NAME, sort) }

        composeRule.onNodeWithTag("library-action-compact").performClick()
        composeRule.onNodeWithTag("lava-menu-item:sort-recent-opened").assertIsNotSelected().performClick()
        composeRule.runOnIdle { assertEquals(LibrarySort.RECENTLY_OPENED, sort) }

        composeRule.runOnIdle { showRecentlyOpened = false }
        composeRule.onNodeWithTag("library-action-compact").performClick()
        composeRule.onNodeWithTag("lava-menu-item:sort-name").assertIsDisplayed()
        composeRule.onAllNodesWithTag("lava-menu-item:sort-recent-opened").assertCountEquals(0)
    }

    @Test
    fun topBarWithoutFolderPaneHasNoMenuAndPutsSettingsAtTheEnd() {
        var settingsClicks = 0
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.width(360.dp)) {
                    LibraryTopBar(rememberTextFieldState(), rememberSearchBarWithGapState(), "Search recent notes",
                        {}, LibraryContentMode.GRID, {}, LibrarySort.RECENTLY_OPENED, {}, LavaWindowWidthClass.COMPACT,
                        onToggleSidebar = null, showRecentlyOpenedSort = true, onOpenSettings = { settingsClicks++ })
                }
            }
        }
        composeRule.onAllNodesWithTag(com.lavacrafter.notes.automation.AutomationTags.homeToggleSidebar).assertCountEquals(0)
        val search = composeRule.onNodeWithTag("library-search-input").getUnclippedBoundsInRoot()
        val settings = composeRule.onNodeWithTag(com.lavacrafter.notes.automation.AutomationTags.appNavSettings)
            .assertIsDisplayed()
        assertTrue("settings sits after the search field", settings.getUnclippedBoundsInRoot().left >= search.right)
        settings.performClick()
        composeRule.runOnIdle { assertEquals(1, settingsClicks) }
    }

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
    fun detailsModeShowsColumnsAndVisibleOverflow() {
        val note = NoteEntity(title = "Details note", folderId = null)
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.requiredWidth(900.dp).height(240.dp)) {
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
                                contextActions = listOf(
                                    LavaContextAction("rename", composeRule.activity.getString(R.string.home_rename), {}),
                                ),
                                onOpen = {},
                            ),
                        ),
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }

        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_details_name)).assertExists()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_details_type)).assertExists()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_details_created)).assertExists()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_details_actions)).assertExists()
        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.home_entry_actions_for, "Details note"),
        )
            .assertExists()
            .assertHasClickAction()
    }

    @Test
    fun compactDetailsUsesReadableListWithoutHeaderAndOpensNote() {
        val note = NoteEntity(id = 31L, title = "Compact note", folderId = null)
        var opened = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.width(400.dp).height(240.dp)) {
                    LibraryContent(
                        mode = LibraryContentMode.DETAILS,
                        entries = listOf(
                            LibraryEntryUiModel(
                                id = "note:${note.id}",
                                kind = LibraryEntryKind.NOTE,
                                title = note.title,
                                createdAt = note.createdAt,
                                secondaryInfo = "Project",
                                note = note,
                                contextActions = listOf(LavaContextAction("rename", "Rename", {})),
                                onOpen = { opened++ },
                            ),
                        ),
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }

        composeRule.onAllNodesWithText(composeRule.activity.getString(R.string.home_details_name)).assertCountEquals(0)
        composeRule.onAllNodesWithText(composeRule.activity.getString(R.string.home_details_type)).assertCountEquals(0)
        composeRule.onAllNodesWithText(composeRule.activity.getString(R.string.home_details_created)).assertCountEquals(0)
        composeRule.onAllNodesWithText(composeRule.activity.getString(R.string.home_details_actions)).assertCountEquals(0)
        composeRule.onNodeWithTag("library-details-icon:note:${note.id}", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("library-details-title:note:${note.id}", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("library-details-date:note:${note.id}", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("library-details-actions:note:${note.id}", useUnmergedTree = true).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("library-entry:note:${note.id}").performClick()

        composeRule.runOnIdle { assertEquals(1, opened) }
    }

    @Test
    fun detailsPresentationMatrixUsesCompactRowsBelow720AndTableAt720() {
        val note = NoteEntity(id = 32L, title = "Matrix note", folderId = null, createdAt = 1L)
        var hostWidth by mutableStateOf(360.dp)
        val headers = listOf(
            R.string.home_details_name,
            R.string.home_details_type,
            R.string.home_details_created,
            R.string.home_details_actions,
        )

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(
                    Modifier
                        .requiredWidth(hostWidth)
                        .height(280.dp)
                        .testTag("home-details-matrix-host"),
                ) {
                    LibraryContent(
                        mode = LibraryContentMode.DETAILS,
                        entries = listOf(
                            LibraryEntryUiModel(
                                id = "note:${note.id}",
                                kind = LibraryEntryKind.NOTE,
                                title = note.title,
                                createdAt = note.createdAt,
                                secondaryInfo = "Project",
                                note = note,
                                contextActions = listOf(LavaContextAction("rename", "Rename", {})),
                                onOpen = {},
                            ),
                        ),
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }

        listOf(
            360 to false,
            600 to false,
            719 to false,
            720 to true,
            900 to true,
            1200 to true,
        ).forEach { (width, expectsTable) ->
            composeRule.runOnIdle { hostWidth = width.dp }
            composeRule.waitForIdle()
            assertDetailsLayoutAtWidth(
                width = width,
                noteId = note.id,
                hostTag = "home-details-matrix-host",
                headerResources = headers,
                expectsTable = expectsTable,
            )
        }
    }

    @Test
    fun foldersAndNotesRenderInSeparateSectionsWithFolderAppearanceAndActions() {
        val folder = FolderEntity(id = 8L, name = "Projects", iconName = "biology", iconColor = "#D32F2F")
        val note = NoteEntity(id = 9L, title = "Meeting notes", folderId = null)
        var openedFolderId: Long? = null
        var openedNoteId: Long? = null

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                LibraryContent(
                    mode = LibraryContentMode.GRID,
                    entries = listOf(
                        LibraryEntryUiModel(
                            id = "folder:${folder.id}",
                            kind = LibraryEntryKind.FOLDER,
                            title = folder.name,
                            createdAt = null,
                            secondaryInfo = null,
                            folder = folder,
                            contextActions = emptyList(),
                            onOpen = { openedFolderId = folder.id },
                        ),
                        LibraryEntryUiModel(
                            id = "note:${note.id}",
                            kind = LibraryEntryKind.NOTE,
                            title = note.title,
                            createdAt = note.createdAt,
                            secondaryInfo = null,
                            note = note,
                            contextActions = emptyList(),
                            onOpen = { openedNoteId = note.id },
                        ),
                    ),
                )
            }
        }

        composeRule.onNodeWithTag("library-folders-section").assertIsDisplayed()
        composeRule.onNodeWithTag("library-notes-section").assertIsDisplayed()
        composeRule.onNodeWithTag("library-folder:${folder.id}").assertIsDisplayed()
        composeRule.onNodeWithTag("library-folder-icon:${folder.id}:biology", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithTag("library-entry:folder:${folder.id}").performClick()
        composeRule.onNodeWithTag("library-entry:note:${note.id}").performClick()

        composeRule.runOnIdle {
            assertEquals(folder.id, openedFolderId)
            assertEquals(note.id, openedNoteId)
        }
    }

    @Test
    fun detailsModeKeepsFoldersInTheStripInsteadOfTheNotesTable() {
        val folder = FolderEntity(id = 1L, name = "Archive")
        val note = NoteEntity(id = 2L, title = "Archive note", folderId = null)

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                LibraryContent(
                    mode = LibraryContentMode.DETAILS,
                    entries = listOf(
                        LibraryEntryUiModel(
                            id = "folder:${folder.id}",
                            kind = LibraryEntryKind.FOLDER,
                            title = folder.name,
                            createdAt = null,
                            secondaryInfo = null,
                            folder = folder,
                            contextActions = emptyList(),
                            onOpen = {},
                        ),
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
                )
            }
        }

        composeRule.onNodeWithTag("library-folders-section").assertIsDisplayed()
        composeRule.onNodeWithTag("library-entry:folder:${folder.id}").assertIsDisplayed()
        composeRule.onNodeWithTag("library-entry:note:${note.id}").assertIsDisplayed()
    }

    @Test
    fun folderOnlyLibraryDoesNotShowAnEmptyNotesSection() {
        val folder = FolderEntity(id = 3L, name = "Reading")

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                LibraryContent(
                    mode = LibraryContentMode.GRID,
                    entries = listOf(
                        LibraryEntryUiModel(
                            id = "folder:${folder.id}",
                            kind = LibraryEntryKind.FOLDER,
                            title = folder.name,
                            createdAt = null,
                            secondaryInfo = null,
                            folder = folder,
                            contextActions = emptyList(),
                            onOpen = {},
                        ),
                    ),
                )
            }
        }

        composeRule.onNodeWithTag("library-folders-section").assertIsDisplayed()
        composeRule.onAllNodesWithTag("library-notes-section").assertCountEquals(0)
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
    fun libraryModeAndEmptyStateExposeDiscoverableActions() {
        var selectedMode by mutableStateOf(LibraryContentMode.GRID)
        var emptyActionCount = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.requiredWidth(320.dp)) {
                    Column {
                        LibraryTopBar(
                            queryState = rememberTextFieldState(),
                            searchBarState = rememberSearchBarWithGapState(),
                            searchPlaceholder = "Search notes",
                            onQueryChange = {},
                            mode = selectedMode,
                            onModeChange = { selectedMode = it },
                            sort = LibrarySort.NAME,
                            onSortChange = {},
                            windowWidthClass = LavaWindowWidthClass.EXPANDED,
                        )
                        LibraryContent(
                            mode = selectedMode,
                            entries = emptyList(),
                            emptyActionLabel = composeRule.activity.getString(R.string.home_new_note),
                            onEmptyAction = { emptyActionCount++ },
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("library-action-compact").performClick()
        composeRule.onNodeWithTag("lava-menu-item:view-grid").assertIsSelected()
        composeRule.onNodeWithTag("lava-menu-item:view-details")
            .assertIsNotSelected()
            .performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_new_note)).performClick()

        composeRule.runOnIdle {
            assertEquals(LibraryContentMode.DETAILS, selectedMode)
            assertEquals(1, emptyActionCount)
        }
        composeRule.onAllNodesWithTag("library-create").assertCountEquals(0)
    }

    @Test
    fun topBarDisplaysPersistentSearchWithoutTheFormerSecondToolbar() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Column {
                    LibraryTopBar(
                        queryState = rememberTextFieldState(),
                        searchBarState = rememberSearchBarWithGapState(),
                        searchPlaceholder = "Search notes",
                        onQueryChange = {},
                        mode = LibraryContentMode.GRID,
                        onModeChange = {},
                        sort = LibrarySort.NAME,
                        onSortChange = {},
                        windowWidthClass = LavaWindowWidthClass.EXPANDED,
                    )
                    LibraryContent(
                        mode = LibraryContentMode.GRID,
                        entries = emptyList(),
                        modifier = Modifier.weight(1f).testTag("library-content"),
                    )
                }
            }
        }

        composeRule.onNodeWithTag("library-top-bar").assertIsDisplayed()
        composeRule.onNodeWithTag("library-search-input").assertIsDisplayed()
        val topBar = composeRule.onNodeWithTag("library-top-bar").fetchSemanticsNode().boundsInRoot
        val content = composeRule.onNodeWithTag("library-content").fetchSemanticsNode().boundsInRoot
        assertTrue("library content starts above the top bar", content.top >= topBar.bottom)
        composeRule.onAllNodesWithTag("library-search").assertCountEquals(0)
        composeRule.onAllNodesWithTag("library-action-search").assertCountEquals(0)
    }

    @Test
    fun typingInPersistentSearchInvokesRouteCallbackImmediately() {
        var query = ""

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                LibraryTopBar(
                    queryState = rememberTextFieldState(),
                    searchBarState = rememberSearchBarWithGapState(),
                    searchPlaceholder = "Search notes",
                    onQueryChange = { query = it },
                    mode = LibraryContentMode.GRID,
                    onModeChange = {},
                    sort = LibrarySort.NAME,
                    onSortChange = {},
                    windowWidthClass = LavaWindowWidthClass.EXPANDED,
                )
            }
        }

        composeRule.onNodeWithTag("library-search-input").performTextInput("project")
        composeRule.runOnIdle { assertEquals("project", query) }
    }

    @Test
    fun folderScopeIsVisibleInPersistentSearchPlaceholder() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                LibraryTopBar(
                    queryState = rememberTextFieldState(),
                    searchBarState = rememberSearchBarWithGapState(),
                    searchPlaceholder = "Search in Projects",
                    onQueryChange = {},
                    mode = LibraryContentMode.GRID,
                    onModeChange = {},
                    sort = LibrarySort.NAME,
                    onSortChange = {},
                    windowWidthClass = LavaWindowWidthClass.EXPANDED,
                )
            }
        }

        composeRule.onNodeWithText("Search in Projects").assertIsDisplayed()
    }

    @Test
    fun compactTopBarUsesOneActualWidthActionsMenu() {
        var hostWidth by mutableStateOf(320.dp)
        var selectedMode by mutableStateOf(LibraryContentMode.GRID)
        var selectedSort by mutableStateOf(LibrarySort.NAME)
        var modeChanges = 0
        var sortChanges = 0
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(
                    Modifier
                        .requiredWidth(hostWidth)
                        .height(120.dp)
                        .testTag("library-compact-host"),
                ) {
                    LibraryTopBar(
                        queryState = rememberTextFieldState(),
                        searchBarState = rememberSearchBarWithGapState(),
                        searchPlaceholder = "Search notes",
                        onQueryChange = {},
                        mode = selectedMode,
                        onModeChange = {
                            modeChanges++
                            selectedMode = it
                        },
                        sort = selectedSort,
                        onSortChange = {
                            sortChanges++
                            selectedSort = it
                        },
                        windowWidthClass = LavaWindowWidthClass.EXPANDED,
                    )
                }
            }
        }

        listOf(320, 360).forEach { width ->
            composeRule.runOnIdle {
                hostWidth = width.dp
                selectedMode = LibraryContentMode.GRID
                selectedSort = LibrarySort.NAME
            }
            composeRule.waitForIdle()

            assertToolbarSearchAndActionsWithinHost(
                hostTag = "library-compact-host",
                width = width,
            )
            assertNoPermanentLibraryToolbarActions()

            composeRule.onNodeWithTag("library-action-compact").performClick()
            composeRule.onNodeWithTag("library-menu-compact").assertIsDisplayed()
            composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_library_view_section))
                .assertIsDisplayed()
            composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_library_sort_section))
                .assertIsDisplayed()
            composeRule.onNodeWithTag("lava-menu-item:view-grid").assertIsSelected()
            composeRule.onNodeWithTag("lava-menu-item:view-details").assertIsNotSelected().performClick()
            composeRule.runOnIdle { assertEquals(LibraryContentMode.DETAILS, selectedMode) }
            composeRule.onAllNodesWithTag("lava-menu-item:view-details").assertCountEquals(0)

            composeRule.onNodeWithTag("library-action-compact").performClick()
            composeRule.onNodeWithTag("lava-menu-item:sort-created").assertIsNotSelected().performClick()
            composeRule.runOnIdle { assertEquals(LibrarySort.CREATED, selectedSort) }
            composeRule.onAllNodesWithTag("lava-menu-item:sort-created").assertCountEquals(0)
        }

        composeRule.runOnIdle {
            assertEquals(2, modeChanges)
            assertEquals(2, sortChanges)
        }
    }

    @Test
    fun tappingTheCompactSearchOpensTheKeyboard() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.requiredWidth(360.dp).height(120.dp)) {
                    LibraryTopBar(
                        queryState = rememberTextFieldState(),
                        searchBarState = rememberSearchBarWithGapState(),
                        searchPlaceholder = "Search notes",
                        onQueryChange = {},
                        mode = LibraryContentMode.GRID,
                        onModeChange = {},
                        sort = LibrarySort.NAME,
                        onSortChange = {},
                        windowWidthClass = LavaWindowWidthClass.COMPACT,
                    )
                }
            }
        }

        composeRule.onNodeWithTag("library-search-input").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.runOnUiThread {
                ViewCompat.getRootWindowInsets(composeRule.activity.window.decorView)
                    ?.isVisible(WindowInsetsCompat.Type.ime()) == true
            }
        }
    }

    @Test
    fun libraryToolbarMatrixUsesCompactActionsOnlyBelow600() {
        var hostWidth by mutableStateOf(320.dp)

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(
                    Modifier
                        .requiredWidth(hostWidth)
                        .height(120.dp)
                        .testTag("home-toolbar-matrix-host"),
                ) {
                    LibraryTopBar(
                        queryState = rememberTextFieldState(),
                        searchBarState = rememberSearchBarWithGapState(),
                        searchPlaceholder = "Search notes",
                        onQueryChange = {},
                        mode = LibraryContentMode.GRID,
                        onModeChange = {},
                        sort = LibrarySort.NAME,
                        onSortChange = {},
                        windowWidthClass = LavaWindowWidthClass.EXPANDED,
                    )
                }
            }
        }

        listOf(320, 360, 600, 719, 720, 900, 1200).forEach { width ->
            composeRule.runOnIdle { hostWidth = width.dp }
            composeRule.waitForIdle()
            val host = composeRule.onNodeWithTag("home-toolbar-matrix-host").getUnclippedBoundsInRoot()
            val search = composeRule.onNodeWithTag("library-search-input").getUnclippedBoundsInRoot()
            assertTrue("search leaves host at $width", search.left.value >= host.left.value - 1f)
            assertTrue("search leaves host at $width", search.right.value <= host.right.value + 1f)
            if (width < 600) {
                val compact = composeRule.onNodeWithTag("library-action-compact").getUnclippedBoundsInRoot()
                assertEquals(48f, compact.right.value - compact.left.value, 0.5f)
                assertEquals(48f, compact.bottom.value - compact.top.value, 0.5f)
                assertNoPermanentLibraryToolbarActions()
            } else {
                composeRule.onAllNodesWithTag("library-action-compact").assertCountEquals(0)
                assertInlineLibraryToolbarActions()
            }
        }
    }

    @Test
    fun expandedTopBarUsesAvailableWidth() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(
                    Modifier
                        .requiredWidth(900.dp)
                        .testTag("library-expanded-host"),
                ) {
                    LibraryTopBar(
                        queryState = rememberTextFieldState(),
                        searchBarState = rememberSearchBarWithGapState(),
                        searchPlaceholder = "Search notes",
                        onQueryChange = {},
                        mode = LibraryContentMode.GRID,
                        onModeChange = {},
                        sort = LibrarySort.NAME,
                        onSortChange = {},
                        windowWidthClass = LavaWindowWidthClass.EXPANDED,
                    )
                }
            }
        }

        val search = composeRule.onNodeWithTag("library-search-input").fetchSemanticsNode().boundsInRoot
        val host = composeRule.onNodeWithTag("library-expanded-host").fetchSemanticsNode().boundsInRoot
        val minimumSearchWidth = with(composeRule.density) { 360.dp.toPx() }
        assertTrue("search input is not wide enough", search.width >= minimumSearchWidth)
        assertTrue("search input leaves host", search.right <= host.right)
    }

    @Test
    fun scopeTitleRemainsVisibleWhileSearching() {
        val folder = FolderEntity(id = 44L, name = "Projects")

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.width(400.dp)) {
                    Column {
                        HomeScopeTitle(
                            selectedFolderId = folder.id,
                            folders = listOf(folder),
                            modifier = Modifier.testTag("library-scope-title"),
                        )
                        LibraryTopBar(
                            queryState = rememberTextFieldState(),
                            searchBarState = rememberSearchBarWithGapState(),
                            searchPlaceholder = "Search in Projects",
                            onQueryChange = {},
                            mode = LibraryContentMode.GRID,
                            onModeChange = {},
                            sort = LibrarySort.NAME,
                            onSortChange = {},
                            windowWidthClass = LavaWindowWidthClass.COMPACT,
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText("Projects").assertIsDisplayed()
        composeRule.onNodeWithTag("library-search-input").performTextInput("project")
        composeRule.onNodeWithTag("library-scope-title").assertIsDisplayed()
        composeRule.onNodeWithText("Projects").assertIsDisplayed()
    }

    @Test
    fun gridCardsRespectActualWidthMinCellResolver() {
        val folder = FolderEntity(id = 50L, name = "A folder with a long name that must use more than one line")
        val notes = listOf(
            NoteEntity(id = 51L, title = "A note with a long title that must use more than one line", folderId = null),
            NoteEntity(id = 52L, title = "Second", folderId = null),
        )
        var hostWidth by mutableStateOf(360.dp)

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(
                    Modifier
                        .requiredWidth(hostWidth)
                        .height(900.dp)
                        .testTag("library-grid-geometry-host"),
                ) {
                    LibraryContent(
                        mode = LibraryContentMode.GRID,
                        entries = listOf(
                            LibraryEntryUiModel(
                                id = "folder:${folder.id}",
                                kind = LibraryEntryKind.FOLDER,
                                title = folder.name,
                                createdAt = null,
                                secondaryInfo = null,
                                folder = folder,
                                contextActions = emptyList(),
                                onOpen = {},
                            ),
                        ) + notes.map { note ->
                            LibraryEntryUiModel(
                                id = "note:${note.id}",
                                kind = LibraryEntryKind.NOTE,
                                title = note.title,
                                createdAt = note.createdAt,
                                secondaryInfo = null,
                                note = note,
                                contextActions = emptyList(),
                                onOpen = {},
                            )
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }

        listOf(360.dp, 600.dp, 840.dp, 1200.dp).forEach { width ->
            composeRule.runOnIdle { hostWidth = width }
            composeRule.waitForIdle()
            val card = composeRule.onNodeWithTag("library-entry:note:${notes.first().id}").fetchSemanticsNode().boundsInRoot
            val folderCard = composeRule.onNodeWithTag("library-entry:folder:${folder.id}").fetchSemanticsNode().boundsInRoot
            val host = composeRule.onNodeWithTag("library-grid-geometry-host").fetchSemanticsNode().boundsInRoot
            val minimum = when {
                width < 600.dp -> 160.dp
                width < 840.dp -> 180.dp
                else -> 220.dp
            }
            val minimumPx = with(composeRule.density) { minimum.toPx() }
            assertTrue("card is smaller than its resolved minimum at $width", card.width >= minimumPx - 4f)
            assertTrue("card leaves host at $width", card.right <= host.right)
            assertTrue("folder and note widths differ at $width", kotlin.math.abs(folderCard.width - card.width) < 2f)

            val folderTitle = composeRule.onNodeWithTag("library-folder-title:folder:${folder.id}", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
            val folderIcon = composeRule.onNodeWithTag("library-folder-icon:${folder.id}:folder", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
            val notePreview = composeRule.onNodeWithTag("library-note-preview:note:${notes.first().id}", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
            val noteTitle = composeRule.onNodeWithTag("library-grid-title:note:${notes.first().id}", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
            assertTrue("folder title is not below its visual card at $width", folderTitle.top >= folderIcon.bottom)
            assertTrue("note title is not below its preview at $width", noteTitle.top >= notePreview.bottom)
            val oneLineTitleHeight = 20.dp
            assertTrue("folder title did not wrap at $width", folderTitle.bottom - folderTitle.top > oneLineTitleHeight)
            assertTrue("note title did not wrap at $width", noteTitle.bottom - noteTitle.top > oneLineTitleHeight)
        }
    }

    @Test
    fun dockedSearchExpandsAndBackCollapsesItsMinimalScopeSurface() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.requiredWidth(600.dp).fillMaxSize()) {
                    LibraryTopBar(
                        queryState = rememberTextFieldState(),
                        searchBarState = rememberSearchBarWithGapState(),
                        searchPlaceholder = "Search notes",
                        onQueryChange = {},
                        mode = LibraryContentMode.GRID,
                        onModeChange = {},
                        sort = LibrarySort.NAME,
                        onSortChange = {},
                        windowWidthClass = LavaWindowWidthClass.EXPANDED,
                    )
                }
            }
        }

        composeRule.onNodeWithTag("library-search-input").performClick()
        composeRule.waitUntil(5_000L) {
            runCatching {
                composeRule.onNodeWithTag("library-search-expanded-content", useUnmergedTree = true).assertIsDisplayed()
            }.isSuccess
        }

        // The expanded search bar is a popup, so Back must go through the focused window.
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag(
                "library-search-expanded-content",
                useUnmergedTree = true,
            ).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun sortMenuUsesSharedSelectableActionsAndDismissesAfterOneCreatedSelection() {
        var sort by mutableStateOf(LibrarySort.NAME)
        var createdSelections = 0
        val sortLabel = composeRule.activity.getString(R.string.home_sort_library)
        val nameLabel = composeRule.activity.getString(R.string.home_sort_name)
        val createdLabel = composeRule.activity.getString(R.string.home_sort_created)

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.requiredWidth(600.dp)) {
                    LibraryTopBar(
                        queryState = rememberTextFieldState(),
                        searchBarState = rememberSearchBarWithGapState(),
                        searchPlaceholder = "Search notes",
                        onQueryChange = {},
                        mode = LibraryContentMode.GRID,
                        onModeChange = {},
                        sort = sort,
                        onSortChange = {
                            if (it == LibrarySort.CREATED) createdSelections++
                            sort = it
                        },
                        windowWidthClass = LavaWindowWidthClass.EXPANDED,
                    )
                }
            }
        }

        composeRule.onNodeWithContentDescription(sortLabel).performClick()
        composeRule.onNodeWithTag("library-menu-sort").assertIsDisplayed()
        composeRule.onNodeWithText(nameLabel).assertIsDisplayed()
        composeRule.onNodeWithText(createdLabel).assertIsDisplayed()
        composeRule.onNodeWithTag("lava-menu-item:sort-name").assertIsSelected()
        composeRule.onNodeWithTag("lava-menu-item:sort-created").assertIsNotSelected().performClick()

        composeRule.runOnIdle {
            assertEquals(LibrarySort.CREATED, sort)
            assertEquals(1, createdSelections)
        }
        composeRule.onAllNodesWithTag("lava-menu-item:sort-created").assertCountEquals(0)

        composeRule.onNodeWithContentDescription(sortLabel).performClick()
        composeRule.onNodeWithTag("lava-menu-item:sort-name").assertIsNotSelected()
        composeRule.onNodeWithTag("lava-menu-item:sort-created").assertIsSelected()
    }

    @Test
    fun detailsRowsReserveOverflowSlotAcrossCompactMediumAndExpandedWidths() {
        val note = NoteEntity(id = 23L, title = "A reasonably long title that must stay clear of actions", folderId = null)
        var hostWidth by mutableStateOf(400.dp)

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    Box(
                        Modifier
                            .width(hostWidth)
                            .height(300.dp)
                            .testTag("library-geometry-host"),
                    ) {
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
                                    contextActions = listOf(LavaContextAction("rename", "Rename", {})),
                                    onOpen = {},
                                ),
                            ),
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }

        listOf(400.dp, 610.dp, 900.dp).forEach { width ->
            composeRule.runOnIdle { hostWidth = width }
            composeRule.waitForIdle()

            val icon = composeRule
                .onNodeWithTag("library-details-icon:note:${note.id}", useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot
            val title = composeRule
                .onNodeWithTag("library-details-title:note:${note.id}", useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot
            val actions = composeRule
                .onNodeWithTag("library-details-actions:note:${note.id}", useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot
            val date = composeRule
                .onNodeWithTag("library-details-date:note:${note.id}", useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot
            val host = composeRule.onNodeWithTag("library-geometry-host").fetchSemanticsNode().boundsInRoot

            assertTrue("icon/title overlap at $width", icon.right <= title.left)
            assertTrue("title/actions overlap at $width", title.right <= actions.left)
            assertTrue("date/actions overlap at $width", date.right <= actions.left)
            assertTrue("actions extend past host at $width", actions.right <= host.right)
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

            composeRule.onNodeWithContentDescription(
                composeRule.activity.getString(R.string.home_entry_actions_for, folderName),
            ).performClick()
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

    private fun assertDetailsLayoutAtWidth(
        width: Int,
        noteId: Long,
        hostTag: String,
        headerResources: List<Int>,
        expectsTable: Boolean,
    ) {
        if (expectsTable) {
            headerResources.forEach { resourceId ->
                val header = composeRule
                    .onNodeWithText(composeRule.activity.getString(resourceId))
                    .assertExists()
                assertNodeWithinHost(
                    description = "details header ${composeRule.activity.getString(resourceId)} at $width",
                    hostTag = hostTag,
                    node = header,
                )
            }
        } else {
            headerResources.forEach { resourceId ->
                composeRule.onAllNodesWithText(composeRule.activity.getString(resourceId)).assertCountEquals(0)
            }
        }

        val entryId = "note:$noteId"
        val icon = composeRule.onNodeWithTag("library-details-icon:$entryId", useUnmergedTree = true)
        val title = composeRule.onNodeWithTag("library-details-title:$entryId", useUnmergedTree = true)
        val date = composeRule.onNodeWithTag("library-details-date:$entryId", useUnmergedTree = true)
        val actions = composeRule.onNodeWithTag("library-details-actions:$entryId", useUnmergedTree = true)

        assertNodeWithinHost("details icon at $width", hostTag, icon)
        assertNodeWithinHost("details title at $width", hostTag, title)
        assertNodeWithinHost("details date at $width", hostTag, date)
        assertNodeWithinHost("details actions at $width", hostTag, actions)

        val titleBounds = title.getUnclippedBoundsInRoot()
        val dateBounds = date.getUnclippedBoundsInRoot()
        val actionsBounds = actions.getUnclippedBoundsInRoot()
        assertTrue("title/actions overlap at $width", titleBounds.right.value <= actionsBounds.left.value)
        assertTrue("date/actions overlap at $width", dateBounds.right.value <= actionsBounds.left.value)
    }

    private fun assertToolbarSearchAndActionsWithinHost(hostTag: String, width: Int) {
        val search = composeRule.onNodeWithTag("library-search-input")
        val compactActions = composeRule.onNodeWithTag("library-action-compact")
        assertNodeWithinHost("search at $width", hostTag, search)
        assertNodeWithinHost("compact actions at $width", hostTag, compactActions)
        val compactBounds = compactActions.getUnclippedBoundsInRoot()
        assertEquals(48f, compactBounds.right.value - compactBounds.left.value, 0.5f)
        assertEquals(48f, compactBounds.bottom.value - compactBounds.top.value, 0.5f)
    }

    private fun assertNoPermanentLibraryToolbarActions() {
        listOf("library-action-sort", "library-action-grid", "library-action-details").forEach { tag ->
            composeRule.onAllNodesWithTag(tag).assertCountEquals(0)
        }
    }

    private fun assertInlineLibraryToolbarActions() {
        listOf("library-action-sort", "library-action-grid", "library-action-details").forEach { tag ->
            composeRule.onNodeWithTag(tag).assertExists()
        }
    }

    private fun assertNodeWithinHost(
        description: String,
        hostTag: String,
        node: SemanticsNodeInteraction,
    ) {
        val bounds = node.getUnclippedBoundsInRoot()
        val host = composeRule.onNodeWithTag(hostTag).getUnclippedBoundsInRoot()
        assertTrue("$description leaves host on the left", bounds.left.value >= host.left.value - 1f)
        assertTrue("$description leaves host on the right", bounds.right.value <= host.right.value + 1f)
        assertTrue("$description leaves host above", bounds.top.value >= host.top.value - 1f)
        assertTrue("$description leaves host below", bounds.bottom.value <= host.bottom.value + 1f)
    }
}
