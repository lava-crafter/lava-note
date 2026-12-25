// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.LibraryContentMode
import com.lavacrafter.notes.data.LibrarySort
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The library's title bar and its entries, in the widths of a phone and a tablet. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1200dp-h900dp-mdpi")
class LibraryScreenRobolectricTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var width by mutableStateOf(384.dp)
    private var searching by mutableStateOf(false)
    private var collapsed by mutableStateOf(false)
    private var mode by mutableStateOf(LibraryContentMode.GRID)
    private var sort by mutableStateOf(LibrarySort.NAME)
    private lateinit var inputMode: InputModeManager
    private val query = TextFieldState()
    private val events = mutableListOf<String>()
    private val shownFolder = FolderEntity(id = 7, name = "Linear algebra with a long name for a phone", iconColor = "#D32F2F")

    @Test
    fun theNameKeepsRoomAndSortAndViewMoveIntoTheMenuInANarrowWindow() {
        showBar()
        listOf(320, 384, 599, 600, 1000).forEach { dp ->
            compose.runOnIdle { width = dp.dp }
            compose.waitForIdle()
            val inline = if (dp >= 600) 1 else 0
            listOf("library-action-sort", "library-action-grid", "library-action-details").forEach {
                compose.onAllNodesWithTag(it).assertCountEquals(inline)
            }
            val title = compose.onNodeWithTag("library-scope-title").getUnclippedBoundsInRoot()
            val search = compose.onNodeWithTag("library-action-search").getUnclippedBoundsInRoot()
            assertTrue("title $title at $dp", title.right - title.left >= 80.dp && title.right <= search.left)
            assertTrue(compose.onNodeWithTag("library-action-more").getUnclippedBoundsInRoot().right <= dp.dp)
        }
    }

    @Test
    fun theMenuOfANarrowWindowHasEveryChoice() {
        showBar()
        fun choose(item: String) {
            compose.onNodeWithTag("library-action-more").performClick()
            compose.onNodeWithTag("lava-menu-item:$item").performClick()
            compose.onAllNodesWithTag("library-menu-more").assertCountEquals(0)
        }
        choose("sort-created")
        choose("view-details")
        choose("select-notes")
        choose("rename")
        compose.runOnIdle {
            assertEquals(LibrarySort.CREATED, sort)
            assertEquals(LibraryContentMode.DETAILS, mode)
            assertEquals(listOf("select", "rename"), events)
        }
        compose.onNodeWithTag("library-action-more").performClick()
        compose.onNodeWithTag("lava-menu-item:sort-created").assertIsSelected()
        compose.onNodeWithTag("lava-menu-item:sort-name").assertIsNotSelected()
    }

    @Test
    fun theBarShowsTheWayUpAndGetsLowerWhenScrolled() {
        showBar()
        compose.onNodeWithText("Home").performClick()
        compose.runOnIdle { assertEquals(listOf("path"), events) }
        val high = compose.onNodeWithTag("library-top-bar").getUnclippedBoundsInRoot().bottom
        compose.runOnIdle { collapsed = true }
        compose.waitForIdle()
        compose.onAllNodesWithTag("library-path").assertCountEquals(0)
        compose.onNodeWithTag("library-scope-title").assertIsDisplayed()
        assertTrue(compose.onNodeWithTag("library-top-bar").getUnclippedBoundsInRoot().bottom < high)
    }

    @Test
    fun searchingTakesThePlaceOfTheNameUntilItIsClosed() {
        showBar()
        compose.onNodeWithTag("library-action-search").performClick()
        compose.onNodeWithTag("library-search-input").assertIsFocused().performTextInput("plan")
        compose.runOnIdle { assertEquals("plan", query.text.toString()) }
        compose.onAllNodesWithTag("library-scope-title").assertCountEquals(0)
        compose.onNodeWithTag("library-search-close").performClick()
        compose.onNodeWithTag("library-scope-title").assertIsDisplayed()
    }

    @Test
    fun sheetsOfAllProportionsStandOnOneLine() {
        val pages = listOf(note(1, 210f, 297f), note(2, 297f, 210f), note(3, 100f, 1000f), note(4, null, null))
        width = 1000.dp
        showContent(pages)
        val sheets = pages.map { compose.onNodeWithTag("library-note-sheet:${it.id}", useUnmergedTree = true).getUnclippedBoundsInRoot() }
        val frames = pages.map { compose.onNodeWithTag("library-note-preview:${it.id}", useUnmergedTree = true).getUnclippedBoundsInRoot() }
        sheets.zip(frames).forEach { (sheet, frame) ->
            assertEquals(sheets[0].bottom.value, sheet.bottom.value, 1f)
            assertTrue("$sheet in $frame", sheet.left >= frame.left - 1.dp && sheet.right <= frame.right + 1.dp && sheet.top >= frame.top - 1.dp)
        }
        fun ratio(i: Int) = (sheets[i].right - sheets[i].left) / (sheets[i].bottom - sheets[i].top)
        assertEquals(210f / 297f, ratio(0), 0.02f)
        assertEquals(297f / 210f, ratio(1), 0.02f)
    }

    @Test
    fun onlyANoteWithoutAPreviewHasAnIconOnItsSheet() {
        val file = File.createTempFile("preview", ".png")
        try {
            val picture = Bitmap.createBitmap(21, 30, Bitmap.Config.ARGB_8888)
            file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
            // Robolectric's graphics find their classes only on the test's thread; the app decodes on another.
            BitmapFactory.decodeFile(file.path)
            fun withPreview(id: Long, path: String) = note(id).let { it.copy(note = it.note?.copy(previewPath = path, previewRevision = 1)) }
            showContent(listOf(note(1), withPreview(2, file.path), withPreview(3, file.path + ".missing")))
            fun icons(id: Int) = compose.onAllNodesWithTag("library-note-no-preview:note:$id", useUnmergedTree = true).fetchSemanticsNodes().size
            listOf(LibraryContentMode.GRID, LibraryContentMode.DETAILS).forEach { shown ->
                compose.runOnIdle { mode = shown }
                compose.waitUntil(5_000L) { icons(3) == 1 }
                assertEquals(1, icons(1))
                assertEquals(0, icons(2))
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun aPhoneHasTwoColumns() {
        showContent(listOf(note(1), note(2)))
        listOf(320, 360, 384).forEach { dp ->
            compose.runOnIdle { width = dp.dp }
            compose.waitForIdle()
            val (first, second) = listOf(1, 2).map { compose.onNodeWithTag("library-entry:note:$it").getUnclippedBoundsInRoot() }
            assertEquals("$dp", first.top, second.top)
            assertTrue("$dp", second.left > first.right)
        }
    }

    @Test
    fun theListStaysWhereItIsWhenAnImportFinishes() {
        val others = (1L..40L).map { note(it) }
        val imported = note(41)
        var entries by mutableStateOf(others + imported.copy(importing = true))
        compose.setContent { LavaNoteTheme(SettingsUiState()) { LibraryContent(mode, entries, Modifier.width(width).height(600.dp)) } }
        listOf(LibraryContentMode.GRID, LibraryContentMode.DETAILS).forEach { shown ->
            compose.runOnIdle { mode = shown; entries = others + imported.copy(importing = true) }
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
            compose.onNode(hasScrollToIndexAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 10f) }
            compose.runOnIdle { entries = others + imported }
            compose.waitForIdle()
            compose.onNodeWithTag("library-entry:note:2").assertIsDisplayed()
            compose.onAllNodesWithTag("library-entry:note:41").assertCountEquals(0)
        }
    }

    @Test
    fun theLargeNoteLeavesRoomForTwoRowsBesideIt() {
        assertEquals("two columns", 0, largeRowsNoteCount(20, 2))
        assertEquals(listOf(3, 5, 7, 9), (3..6).map { largeRowsNoteCount(20, it) })
        assertEquals("fewer notes than places", 4, largeRowsNoteCount(4, 6))
        assertEquals(0, largeRowsNoteCount(0, 6))
    }

    @Test
    fun theLargeFirstNoteIsAsHighAsTheTwoRowsBesideItAndTheGridGoesOnBelow() {
        var notes by mutableStateOf(listOf(note(1), note(2), note(3).copy(title = "A title that is so long that it needs a second line")) + (4L..30L).map { note(it) })
        width = 800.dp // Four columns.
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) { LibraryContent(mode, notes, Modifier.width(width).height(900.dp), largeFirstNote = true) }
        }
        fun card(id: Int) = compose.onNodeWithTag("library-entry:note:$id").getUnclippedBoundsInRoot()
        fun assertSame(what: String, expected: Dp, actual: Dp) = assertEquals(what, expected.value, actual.value, 1.01f)
        val (first, second, third, fourth) = (1..4).map(::card)
        val (fifth, sixth) = (5..6).map(::card)
        assertSame("the rows beside it start with it", first.top, second.top)
        assertSame("the third note is beside the second", second.top, third.top)
        assertSame("the second row", second.left, fourth.left)
        assertSame("ends with the second row", fourth.bottom, first.bottom)
        assertSame("the columns go on", third.left, card(9).left)
        assertSame("below it", first.left, sixth.left)
        assertSame("two columns wide", card(7).right, first.right)
        assertTrue("$fifth and $sixth", sixth.top > fifth.bottom)
        // A tap on it opens it as before.
        compose.onNodeWithTag("library-entry:note:1").performClick()
        compose.runOnIdle { assertEquals(listOf("open note:1"), events) }

        // Alone, and with one row beside it, it has its own height.
        listOf(1, 3).forEach { count ->
            compose.runOnIdle { notes = (1L..count).map { note(it) } }
            compose.waitForIdle()
            val large = card(1)
            assertTrue("$count: $large", large.bottom - large.top > (large.right - large.left) * 1.3f)
        }
        // Not in the list, nor where there are two columns.
        compose.runOnIdle { notes = (1L..9L).map { note(it) }; width = 384.dp }
        compose.waitForIdle()
        assertSame("two columns", card(1).bottom - card(1).top, card(2).bottom - card(2).top)
        compose.runOnIdle { width = 800.dp; mode = LibraryContentMode.DETAILS }
        compose.waitForIdle()
        assertSame("list", card(1).bottom - card(1).top, card(2).bottom - card(2).top)
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-mdpi")
    fun aLowWindowHasNoLargeNote() {
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) { LibraryContent(mode, (1L..9L).map { note(it) }, Modifier.width(800.dp).height(360.dp), largeFirstNote = true) }
        }
        val (first, second, fourth) = listOf(1, 2, 4).map { compose.onNodeWithTag("library-entry:note:$it").getUnclippedBoundsInRoot() }
        assertEquals((second.right - second.left).value, (first.right - first.left).value, 1.01f)
        assertEquals("four in the first row", first.top.value, fourth.top.value, 1.01f)
    }

    @Test
    fun moreThanTwoRowsOfFoldersOpenOnRequest() {
        showContent((1L..6L).map(::folder) + note(1))
        compose.onNodeWithTag("library-entry:folder:3").assertIsDisplayed()
        compose.onAllNodesWithTag("library-entry:folder:4").assertCountEquals(0)
        val tile = compose.onNodeWithTag("library-entry:folder:1").getUnclippedBoundsInRoot()
        assertEquals(56f, (tile.bottom - tile.top).value, 1f)
        compose.onNodeWithTag("library-more-folders").performClick()
        compose.onNodeWithTag("library-entry:folder:6").assertIsDisplayed()
        compose.onAllNodesWithTag("library-more-folders").assertCountEquals(0)
    }

    @Test
    fun theActionsOpenByLongPressRightClickAndMenuKeyWithoutOpeningTheEntry() {
        showContent(listOf(folder(1), note(1)))
        fun assertMenuThenClose(entry: String) {
            compose.onNodeWithTag("lava-menu-item:rename", useUnmergedTree = true).performClick()
            compose.waitForIdle()
            assertEquals(entry, listOf("rename"), events)
            events.clear()
        }
        listOf(LibraryContentMode.GRID, LibraryContentMode.DETAILS).forEach { shown ->
            compose.runOnIdle { mode = shown }
            compose.waitForIdle()
            listOf("library-entry:folder:1", "library-entry:note:1").forEach { entry ->
                compose.onNodeWithTag(entry).performTouchInput { longClick() }
                assertMenuThenClose(entry)
                compose.onNodeWithTag(entry).performMouseInput { rightClick() }
                assertMenuThenClose(entry)
            }
        }
        val action = compose.onNode(hasLongClickLabel("More actions for Note 1"), useUnmergedTree = true)
        // Entries take the focus only while a keyboard is used.
        compose.runOnIdle { inputMode.requestInputMode(InputMode.Keyboard) }
        action.requestFocus()
        action.performKeyInput { pressKey(Key.Menu) }
        assertMenuThenClose("menu key")
        compose.onNodeWithTag("library-entry:note:1").performClick()
        assertEquals(listOf("open note:1"), events)
    }

    @Test
    fun scrollingIsReportedAndAnotherPlaceStartsAtTheTop() {
        var place by mutableStateOf(1)
        var scrolled = false
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                LibraryContent(mode, (1L..80L).map { note(it) }, Modifier.width(width).height(600.dp), location = place, onScrolledChange = { scrolled = it }) {
                    Text("Header")
                }
            }
        }
        compose.onNodeWithText("Header").assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(30)
        compose.runOnIdle { assertTrue(scrolled); place = 2 }
        compose.waitForIdle()
        compose.onNodeWithText("Header").assertIsDisplayed()
        compose.runOnIdle { assertFalse(scrolled) }
    }

    @Test
    fun aNoteThatIsImportedComesFirstAndCannotBeUsedYet() {
        var importing by mutableStateOf(true)
        width = 800.dp
        fun imported() = note(9).copy(importing = importing, contextActions = if (importing) emptyList() else listOf(rename()))
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                LibraryContent(mode, listOf(folder(1), note(1), note(2), imported()), Modifier.width(width).height(900.dp), largeFirstNote = true)
            }
        }
        fun card(id: Int) = compose.onNodeWithTag("library-entry:note:$id")
        listOf(LibraryContentMode.GRID, LibraryContentMode.DETAILS).forEach { shown ->
            compose.runOnIdle { mode = shown }
            compose.waitForIdle()
            assertTrue(card(9).getUnclippedBoundsInRoot().bottom <= card(1).getUnclippedBoundsInRoot().top)
            compose.onNodeWithTag("library-note-importing:note:9", useUnmergedTree = true).assertExists()
            card(9).performClick()
            card(9).performTouchInput { longClick() }
            compose.onAllNodesWithTag("lava-menu-item:rename", useUnmergedTree = true).assertCountEquals(0)
            compose.runOnIdle { assertEquals(emptyList<String>(), events) }
        }
        compose.runOnIdle { importing = false }
        compose.onAllNodesWithTag("library-note-importing:note:9", useUnmergedTree = true).assertCountEquals(0)
        assertTrue("in its place", card(9).getUnclippedBoundsInRoot().top > card(2).getUnclippedBoundsInRoot().top)
        card(9).performClick()
        compose.runOnIdle { assertEquals(listOf("open note:9"), events) }
    }

    @Test
    fun aNoteIsBroughtIntoViewOnceItIsThere() {
        var notes by mutableStateOf(emptyList<LibraryEntryUiModel>())
        var shown = 0
        var target by mutableStateOf<String?>("note:70")
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                LibraryContent(mode, (1L..9L).map(::folder) + notes, Modifier.width(width).height(600.dp), scrollTo = target, onScrolledTo = { shown++; target = null }) {
                    Text("Header")
                }
            }
        }
        compose.runOnIdle { assertEquals("not read yet", 0, shown); notes = (1L..80L).map { note(it) } }
        compose.onNodeWithTag("library-entry:note:70").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, shown); mode = LibraryContentMode.DETAILS; target = "note:40" }
        compose.onNodeWithTag("library-entry:note:40").assertIsDisplayed()
        compose.runOnIdle { assertEquals(2, shown) }
    }

    @Test
    fun aLongPathShowsItsEnd() {
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.width(384.dp)) {
                    LibraryTitleBar(
                        title = "Here", queryState = query, searching = false, onSearchingChange = {}, searchPlaceholder = "", onQueryChange = {},
                        mode = mode, onModeChange = {}, sort = sort, onSortChange = {}, path = (1..9).map { LibraryPathItem("Folder level $it") {} },
                    )
                }
            }
        }
        compose.onNodeWithText("Folder level 9").assertIsDisplayed()
        compose.onNodeWithText("Folder level 1").assertIsNotDisplayed()
    }

    @Test
    fun theResultsOfASearchStartAtTheTop() {
        var typed by mutableStateOf("")
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                LibraryContent(mode, (1L..80L).map { note(it) }.filter { typed in it.title }, Modifier.width(width).height(600.dp), query = typed)
            }
        }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(60)
        compose.runOnIdle { typed = "1" }
        compose.waitForIdle()
        compose.onNodeWithTag("library-entry:note:1").assertIsDisplayed()
    }

    @Test
    fun aListAtItsTopStaysThereWhenItsFirstEntryChanges() {
        var reversed by mutableStateOf(false)
        var header by mutableStateOf(false)
        var scrolled = false
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                LibraryContent(
                    mode, (1L..80L).map { note(it) }.let { if (reversed) it.reversed() else it }, Modifier.width(width).height(600.dp),
                    onScrolledChange = { scrolled = it }, header = if (header) ({ Text("Header", Modifier.height(80.dp)) }) else null,
                )
            }
        }
        listOf(LibraryContentMode.GRID, LibraryContentMode.DETAILS).forEach { shown ->
            compose.runOnIdle { mode = shown; reversed = false }
            compose.waitForIdle()
            compose.runOnIdle { reversed = true }
            compose.waitForIdle()
            compose.onNodeWithTag("library-entry:note:80").assertIsDisplayed()
            compose.runOnIdle { header = true }
            compose.waitForIdle()
            compose.onNodeWithText("Header").assertIsDisplayed()
            compose.runOnIdle { assertFalse(scrolled); header = false }
            compose.waitForIdle()
            compose.onNodeWithTag("library-entry:note:80").assertIsDisplayed()
        }
        // Further down, the notes on the screen stay.
        compose.runOnIdle { reversed = false }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(40)
        compose.runOnIdle { header = true }
        compose.waitForIdle()
        compose.onNodeWithTag("library-entry:note:41").assertIsDisplayed()
    }

    @Test
    fun aDeletedNoteOffersItsActionsOnATapAndADeletedFolderHasAButton() {
        showContent(listOf(folder(1).copy(deleted = true), note(1).copy(deleted = true)))
        listOf(LibraryContentMode.GRID, LibraryContentMode.DETAILS).forEach { shown ->
            compose.runOnIdle { mode = shown; events.clear() }
            compose.waitForIdle()
            compose.onNodeWithTag("library-entry:note:1").performClick()
            compose.onNodeWithTag("lava-menu-item:rename", useUnmergedTree = true).performClick()
            compose.onNodeWithContentDescription("More actions for Folder 1").performClick()
            compose.onNodeWithTag("lava-menu-item:rename", useUnmergedTree = true).performClick()
            compose.onNodeWithText("Folder 1").performClick()
            compose.runOnIdle { assertEquals(listOf("rename", "rename", "open folder:1"), events) }
        }
    }

    @Test
    fun aDeletedFolderHasRoomForItsName() {
        showContent((1L..3L).map { folder(it).copy(deleted = true) } + note(1).copy(deleted = true))
        listOf(320, 360, 384, 600, 1000).forEach { dp ->
            compose.runOnIdle { width = dp.dp }
            compose.waitForIdle()
            val title = compose.onNodeWithTag("library-folder-title:folder:1", useUnmergedTree = true).getUnclippedBoundsInRoot()
            val more = compose.onNodeWithContentDescription("More actions for Folder 1").getUnclippedBoundsInRoot()
            assertTrue("$dp: $title, $more", more.left - title.left >= 150.dp)
        }
    }

    @Test
    fun aPlaceChangeIsOnlyReportedOnceThePlaceIsKnown() {
        var place by mutableStateOf<Pair<Long?, Long?>>(-1L to null)
        var known by mutableStateOf(false)
        var changes = 0
        val restoration = StateRestorationTester(compose)
        restoration.setContent { OnPlaceChange(place, known) { changes++ } }
        fun move(to: Pair<Long?, Long?>, isKnown: Boolean = true): Int {
            compose.runOnIdle { place = to; known = isKnown }
            compose.waitForIdle()
            return changes
        }
        assertEquals("landing on All Notes", 1, move(null to null))
        // The process ends: the library starts at home again until its landing place is read.
        compose.runOnIdle { place = -1L to null; known = false }
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertEquals("restored", 1, move(null to null))
        assertEquals("Trash", 2, move(-2L to null))
        assertEquals("a folder in Trash", 3, move(-2L to 5L))
        assertEquals("still there", 3, move(-2L to 5L))
    }

    @Test
    fun theSelectionBarFitsAPhoneAndOffersOnlyWhatIsPossible() {
        var count by mutableStateOf(0)
        val pressed = mutableListOf<String>()
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.width(336.dp)) {
                    HomeNoteSelectionBar(
                        count = count, allSelected = count == 120, busy = false, error = null,
                        onSelectAll = { pressed += "all" }, onClear = { pressed += "none" }, onMove = { pressed += "move" },
                        onDelete = { pressed += "delete" }, onClose = { pressed += "close" },
                    )
                }
            }
        }
        compose.onNodeWithTag("home-selection-move").assertIsNotEnabled()
        compose.onNodeWithTag("home-selection-delete").assertIsNotEnabled()
        compose.onNodeWithTag("home-select-all").performClick()
        count = 120
        compose.onNodeWithText("120 selected").assertIsDisplayed()
        val bar = compose.onNodeWithTag("home-note-selection").getUnclippedBoundsInRoot()
        listOf("home-select-none", "home-selection-move", "home-selection-delete", "home-selection-close").forEach { tag ->
            val button = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertTrue("$tag $button in $bar", button.right <= bar.right && button.right - button.left >= 48.dp)
            compose.onNodeWithTag(tag).performClick()
        }
        assertEquals(listOf("all", "none", "move", "delete", "close"), pressed)
    }

    private fun hasLongClickLabel(label: String) = SemanticsMatcher("long click: $label") {
        it.config.getOrNull(SemanticsActions.OnLongClick)?.label == label
    }

    private fun rename() = LavaContextAction("rename", "Rename", { events += "rename" })

    private fun note(id: Long, pageWidth: Float? = null, pageHeight: Float? = null) = LibraryEntryUiModel(
        id = "note:$id", kind = LibraryEntryKind.NOTE, title = "Note $id", createdAt = id, secondaryInfo = null,
        note = NoteEntity(id = id, title = "Note $id", folderId = null, canvasWidth = pageWidth, canvasPageHeight = pageHeight),
        contextActions = listOf(rename()), onOpen = { events += "open note:$id" },
    )

    private fun folder(id: Long) = LibraryEntryUiModel(
        id = "folder:$id", kind = LibraryEntryKind.FOLDER, title = "Folder $id", createdAt = null, secondaryInfo = null,
        folder = FolderEntity(id = id, name = "Folder $id"), contextActions = listOf(rename()), onOpen = { events += "open folder:$id" },
    )

    private fun showContent(entries: List<LibraryEntryUiModel>) = compose.setContent {
        inputMode = LocalInputModeManager.current
        LavaNoteTheme(SettingsUiState()) { LibraryContent(mode, entries, Modifier.width(width).height(800.dp)) }
    }

    private fun showBar() = compose.setContent {
        LavaNoteTheme(SettingsUiState()) {
            Box(Modifier.width(width)) {
                LibraryTitleBar(
                    title = shownFolder.name, queryState = query, searching = searching, onSearchingChange = { searching = it },
                    searchPlaceholder = "Search", onQueryChange = {}, mode = mode, onModeChange = { mode = it }, sort = sort, onSortChange = { sort = it },
                    path = listOf(LibraryPathItem("Home") { events += "path" }, LibraryPathItem("Math") {}), folder = shownFolder, collapsed = { collapsed },
                    onToggleSidebar = {}, onSelectNotes = { events += "select" }, folderActions = listOf(rename()), onOpenSettings = {},
                )
            }
        }
    }
}
