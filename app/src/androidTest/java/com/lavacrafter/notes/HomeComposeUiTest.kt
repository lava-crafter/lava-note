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
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.SearchBarValue
import androidx.compose.material3.rememberSearchBarWithGapState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.UiShapeProfile
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.data.LibraryContentMode
import com.lavacrafter.notes.library.ui.LibraryContent
import com.lavacrafter.notes.library.ui.LibraryEntryKind
import com.lavacrafter.notes.library.ui.LibraryEntryUiModel
import com.lavacrafter.notes.library.ui.LibrarySort
import com.lavacrafter.notes.library.ui.LibraryTopBar
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.ui.design.component.LavaFabMenu
import com.lavacrafter.notes.ui.design.component.LavaFabMenuAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HomeComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun noteGridRendersMinimalNoteCardAndInvokesClick() {
        val note = NoteEntity(title = "Compose note", folderId = null)
        var clickedNote: NoteEntity? = null

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                NoteGrid(
                    notes = listOf(note),
                    onNoteClick = { clickedNote = it },
                    onNoteLongClick = {},
                )
            }
        }

        composeRule.onNodeWithTag(AutomationTags.noteCard(note.id))
            .assertIsDisplayed()
            .assertHasClickAction()
            .performClick()

        composeRule.runOnIdle {
            assertEquals(note, clickedNote)
        }
    }

    @Test
    fun detailsModeShowsColumnsAndVisibleOverflow() {
        val note = NoteEntity(title = "Details note", folderId = null)
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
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
                )
            }
        }

        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_details_name)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_details_type)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_details_created)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_details_actions)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.home_entry_actions_for, "Details note"),
        )
            .assertIsDisplayed()
            .assertHasClickAction()
    }

    @Test
    fun foldersAndNotesRenderInSeparateSectionsWithFolderAppearanceAndActions() {
        val folder = FolderEntity(id = 8L, name = "Projects", iconName = "work", iconColor = "#D32F2F")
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
        composeRule.onNodeWithTag("library-folder-icon:${folder.id}:work", useUnmergedTree = true)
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

        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.home_grid_view),
        ).assertIsSelected()
        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.home_details_view),
        )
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
    fun compactTopBarKeepsSearchAndActionsInSeparateAccessibleTargets() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(
                    Modifier
                        .width(400.dp)
                        .testTag("library-compact-host"),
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
                        windowWidthClass = LavaWindowWidthClass.COMPACT,
                    )
                }
            }
        }

        val sort = composeRule.onNodeWithTag("library-action-sort").fetchSemanticsNode().boundsInRoot
        val grid = composeRule.onNodeWithTag("library-action-grid").fetchSemanticsNode().boundsInRoot
        val details = composeRule.onNodeWithTag("library-action-details").fetchSemanticsNode().boundsInRoot
        val host = composeRule.onNodeWithTag("library-compact-host").fetchSemanticsNode().boundsInRoot

        assertTrue("sort/grid targets overlap", sort.right <= grid.left)
        assertTrue("grid/details targets overlap", grid.right <= details.left)
        assertTrue("sort target leaves compact host", sort.right <= host.right)
        assertTrue("details target leaves compact host", details.right <= host.right)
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
    fun dockedSearchExpandsAndBackCollapsesItsMinimalScopeSurface() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    LibraryTopBar(
                        queryState = rememberTextFieldState(),
                        searchBarState = rememberSearchBarWithGapState(initialValue = SearchBarValue.Expanded),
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

        composeRule.onNodeWithTag("library-search-expanded-content", useUnmergedTree = true).assertIsDisplayed()

        composeRule.activity.onBackPressedDispatcher.onBackPressed()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("library-search-expanded-content", useUnmergedTree = true).assertCountEquals(0)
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

        composeRule.onNodeWithContentDescription(sortLabel).performClick()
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
