// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasRequestFocusAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.HomeSidebar
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.LibraryContentMode
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.library.FolderHierarchy
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Dragging notes and folders from the content and the tree onto folders, Home and Trash. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1200dp-h800dp-mdpi")
class LibraryDragRobolectricTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val folders = listOf(
        FolderEntity(id = 1, name = "Physics"),
        FolderEntity(id = 2, name = "Waves", parentId = 1),
        FolderEntity(id = 3, name = "History"),
    )
    private val drag = LibraryDragState()
    private val drops = mutableListOf<Pair<LibraryDragItem, LibraryDropTarget>>()
    private val opened = mutableListOf<String>()
    private val menus = mutableListOf<String>()
    private var expanded by mutableStateOf(emptySet<Long>())
    private var selected by mutableStateOf<Set<Long>?>(null)

    /** Whether something floats over the folder tile of History. */
    private var covered by mutableStateOf(false)
    private var historyTile = Rect.Zero
    private var direction = LayoutDirection.Ltr
    private var notesIn: Long? = null
    private var manyNotes = false

    @Test
    fun aNoteGoesIntoAFolderOfTheTreeOrOfTheContent() {
        show()
        drag("library-entry:note:10", AutomationTags.folderItem(3))
        drag("library-entry:note:10", "library-entry:folder:1")
        drag("library-entry:note:11", "home-scope-trash")
        assertEquals(listOf(folder(3), folder(1), LibraryDropTarget.Trash), drops.map { it.second })
        assertEquals(listOf(setOf(10L), setOf(10L), setOf(11L)), drops.map { (it.first as LibraryDragItem.Notes).ids })
        assertEquals("a drag is no tap", emptyList<String>(), opened)
        compose.onAllNodesWithTag("lava-menu-header", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun aDropThatChangesNothingOrIsNotAllowedIsNoDrop() {
        expanded = setOf(1)
        show()
        // The notes are at the top level already, and a folder cannot go into itself or what it holds.
        drag("library-entry:note:10", AutomationTags.homeFolder)
        drag(AutomationTags.folderItem(1), AutomationTags.folderItem(2))
        drag(AutomationTags.folderItem(2), AutomationTags.folderItem(1))
        drag("library-entry:note:10", "library-entry:note:11")
        assertEquals(emptyList<Any>(), drops)

        drag(AutomationTags.folderItem(2), AutomationTags.homeFolder)
        assertEquals(folder(null), drops.single().second)
    }

    @Test
    fun aSelectionIsDraggedAsAWhole() {
        selected = setOf(10, 11)
        show()
        start("library-entry:note:10")
        moveOnto(AutomationTags.folderItem(3))
        compose.onNodeWithText("2 notes").assertIsDisplayed()
        release()
        assertEquals(setOf(10L, 11L), (drops.single().first as LibraryDragItem.Notes).ids)
        compose.onAllNodesWithTag("library-drag").assertCountEquals(0)
    }

    @Test
    fun holdingOverACollapsedFolderShowsItsFolders() {
        show()
        compose.onAllNodesWithTag(AutomationTags.folderItem(2)).assertCountEquals(0)
        start("library-entry:note:10")
        moveOnto(AutomationTags.folderItem(1))
        compose.mainClock.advanceTimeBy(700)
        compose.waitForIdle()
        moveOnto(AutomationTags.folderItem(2))
        release()
        assertEquals(folder(2), drops.single().second)
    }

    @Test
    fun holdingOverTheFolderANoteIsInShowsItsFoldersToo() {
        notesIn = 1
        show()
        start("library-entry:note:10")
        moveOnto(AutomationTags.folderItem(1))
        compose.mainClock.advanceTimeBy(700)
        compose.waitForIdle()
        moveOnto(AutomationTags.folderItem(2))
        release()
        assertEquals(folder(2), drops.single().second)
    }

    @Test
    fun holdingOverAFolderOfTheContentLeavesTheTreeAsItIs() {
        show()
        start("library-entry:note:10")
        moveOnto("library-entry:folder:1")
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals(emptySet<Long>(), expanded)
        release()
        assertEquals(folder(1), drops.single().second)
    }

    @Test
    fun aFolderBehindWhatFloatsOverTheContentTakesNoDrop() {
        show()
        historyTile = compose.onNodeWithTag("library-entry:folder:3").fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { covered = true }
        drag("library-entry:note:10", "library-entry:folder:3")
        assertEquals(emptyList<Any>(), drops)
        // Beside it the content still takes drops, and so it does once it is gone.
        drag("library-entry:note:10", "library-entry:folder:1")
        assertEquals(folder(1), drops.single().second)
        covered = false
        compose.waitForIdle()
        drag("library-entry:note:10", "library-entry:folder:3")
        assertEquals(folder(3), drops.last().second)
    }

    @Test
    fun aSlowSwipePicksUpNothing() {
        show()
        val from = center("library-entry:note:10"); val to = center("library-entry:note:11"); val folder = center(AutomationTags.folderItem(3))
        compose.onRoot().performTouchInput {
            down(from)
            repeat(10) { step -> advanceEventTime(viewConfiguration.longPressTimeoutMillis / 8); moveTo(from + (to - from) * ((step + 1) / 10f)) }
            moveTo(folder)
            up()
        }
        compose.waitForIdle()
        assertEquals(emptyList<Any>(), drops)
        compose.onAllNodesWithTag("lava-menu-item:rename").assertCountEquals(0)
    }

    @Test
    fun aSlowPressOnTheArrowOfAFolderOnlyExpandsIt() {
        show()
        compose.onNodeWithContentDescription("Expand Physics").performTouchInput { longClick() }
        compose.waitForIdle()
        assertEquals(setOf(1L), expanded)
        compose.onAllNodesWithTag("lava-menu-item:rename").assertCountEquals(0)
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test
    fun holdingEnterOpensTheMenusAndPressingItOpensTheItem() {
        show()
        listOf("library-entry:note:10" to "note:10", AutomationTags.folderItem(3) to "folder:3").forEach { (tag, id) ->
            val focus = compose.onNode(hasRequestFocusAction() and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag))) and hasClickAction())
            focus.requestFocus()
            focus.performKeyInput { pressKey(Key.Enter) }
            compose.waitForIdle()
            assertEquals(id, opened.last())
            opened.clear()
            focus.performKeyInput { keyDown(Key.Enter); advanceEventTime(viewConfiguration.longPressTimeoutMillis + 200) }
            compose.waitForIdle()
            compose.onAllNodesWithTag("lava-menu-item:rename").assertCountEquals(0)
            focus.performKeyInput { keyUp(Key.Enter) }
            compose.waitForIdle()
            compose.onNodeWithTag("lava-menu-item:rename").performClick()
            compose.waitForIdle()
            assertEquals("a held key is no click", emptyList<String>(), opened)
        }
        assertEquals(listOf("note:10", "folder:3"), menus)
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test
    fun holdingEnterWhileSelectingIsAClickAndOpensNoMenuLater() {
        selected = setOf(11)
        show()
        val focus = compose.onNode(hasRequestFocusAction() and hasAnyAncestor(hasTestTag("library-entry:note:10")) and hasText("Note 10"))
        focus.requestFocus()
        focus.performKeyInput { keyDown(Key.Enter); advanceEventTime(viewConfiguration.longPressTimeoutMillis + 200); keyUp(Key.Enter) }
        compose.waitForIdle()
        assertEquals(listOf("note:10"), opened)
        compose.runOnIdle { selected = null }
        compose.onAllNodesWithTag("lava-menu-item:rename").assertCountEquals(0)
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test
    fun afterAMenuOpenedByKeyATapAndADragAreAsBefore() {
        show()
        val focus = compose.onNode(hasRequestFocusAction() and (hasTestTag(AutomationTags.folderItem(3)) or hasAnyAncestor(hasTestTag(AutomationTags.folderItem(3)))) and hasClickAction())
        focus.requestFocus()
        focus.performKeyInput { keyDown(Key.Enter); advanceEventTime(viewConfiguration.longPressTimeoutMillis + 600); keyUp(Key.Enter) }
        compose.waitForIdle()
        compose.onNodeWithTag("lava-menu-item:rename").performClick()
        compose.waitForIdle()
        start(AutomationTags.folderItem(3))
        moveOnto(AutomationTags.folderItem(1))
        compose.onAllNodesWithTag("lava-menu-item:rename").assertCountEquals(0)
        release()
        assertEquals(folder(1), drops.single().second)
        compose.onNodeWithTag(AutomationTags.folderItem(3)).performClick()
        assertEquals(listOf("folder:3"), opened)
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test
    fun holdingEnterOnTheArrowOfAFolderExpandsItAndTheNextTapOpensTheFolder() {
        show()
        val arrow = compose.onNodeWithContentDescription("Expand Physics")
        arrow.requestFocus()
        arrow.performKeyInput { keyDown(Key.Enter); advanceEventTime(viewConfiguration.longPressTimeoutMillis + 200); keyUp(Key.Enter) }
        compose.waitForIdle()
        assertEquals(setOf(1L), expanded)
        compose.onAllNodesWithTag("lava-menu-item:rename").assertCountEquals(0)
        compose.onNodeWithTag(AutomationTags.folderItem(1)).performClick()
        assertEquals(listOf("folder:1"), opened)
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test
    fun aKeyThatTheSystemCancelsOpensNothing() {
        show()
        compose.onNode(hasRequestFocusAction() and hasAnyAncestor(hasTestTag("library-entry:note:10")) and hasClickAction()).requestFocus()
        val root = requireNotNull(compose.onRoot().fetchSemanticsNode().root)
        fun send(action: Int, flags: Int, down: Long, at: Long) = compose.runOnUiThread {
            root.sendKeyEvent(
                androidx.compose.ui.input.key.KeyEvent(
                    android.view.KeyEvent(down, at, action, android.view.KeyEvent.KEYCODE_ENTER, 0, 0, 0, 0, flags),
                ),
            )
        }
        send(android.view.KeyEvent.ACTION_DOWN, 0, down = 0, at = 0)
        send(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.FLAG_CANCELED, down = 0, at = 2_000)
        compose.waitForIdle()
        assertEquals(emptyList<String>(), opened)
        compose.onAllNodesWithTag("lava-menu-item:rename").assertCountEquals(0)
        send(android.view.KeyEvent.ACTION_DOWN, 0, down = 3_000, at = 3_000)
        send(android.view.KeyEvent.ACTION_UP, 0, down = 3_000, at = 3_050)
        compose.waitForIdle()
        assertEquals("a press after that is one again", listOf("note:10"), opened)
    }

    @Test
    fun aSlowTapSelectsANoteLikeAQuickOne() {
        selected = setOf(11)
        show()
        compose.onNodeWithTag("library-entry:note:10").performTouchInput { longClick() }
        compose.onNodeWithTag("library-entry:note:10").performClick()
        compose.waitForIdle()
        assertEquals(listOf("note:10", "note:10"), opened)
        compose.onAllNodesWithTag("lava-menu-item:rename").assertCountEquals(0)
    }

    @Test
    fun aLongPressInPlaceStillOpensTheMenus() {
        show()
        listOf("library-entry:note:10", "library-entry:folder:3", AutomationTags.folderItem(3)).forEach { tag ->
            compose.onNodeWithTag(tag).performTouchInput { longClick() }
            compose.waitForIdle()
            compose.onNodeWithTag("lava-menu-item:rename").performClick()
            compose.waitForIdle()
        }
        assertEquals(listOf("note:10", "folder:3", "folder:3"), menus)
        assertEquals(emptyList<Any>(), drops)
        assertEquals(emptyList<String>(), opened)
    }

    /** Below 840dp the tree lies over the content, whose folders must not take a drop through it. */
    @Test
    fun aDragFromAPaneOverTheContentStaysInThePane() {
        show(LavaWindowClass(LavaWindowWidthClass.MEDIUM))
        compose.onNodeWithText("Menu").performClick()
        compose.waitForIdle()
        drag(AutomationTags.folderItem(3), "library-entry:folder:1")
        assertEquals(emptyList<Any>(), drops)
        drag(AutomationTags.folderItem(3), AutomationTags.folderItem(1))
        assertEquals(folder(1), drops.single().second)
    }

    /** Undo is offered in the content, so nothing may lie over it. */
    @Test
    fun aDropFromAPaneOverTheContentClosesThePane() {
        show(LavaWindowClass(LavaWindowWidthClass.MEDIUM))
        compose.onNodeWithText("Menu").performClick()
        compose.waitForIdle()
        drag(AutomationTags.folderItem(3), AutomationTags.folderItem(3))
        compose.onNodeWithTag("home-folder-pane").assertIsDisplayed()
        drag(AutomationTags.folderItem(3), AutomationTags.folderItem(1))
        compose.onAllNodesWithTag("home-folder-pane").assertCountEquals(0)
    }

    @Test
    fun aDropFromTheDrawerClosesTheDrawer() {
        show(LavaWindowClass(LavaWindowWidthClass.COMPACT))
        compose.onNodeWithText("Menu").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(AutomationTags.folderItem(3)).assertIsDisplayed()
        drag(AutomationTags.folderItem(3), AutomationTags.folderItem(1))
        assertEquals(folder(1), drops.single().second)
        compose.onNodeWithTag(AutomationTags.folderItem(3)).assertIsNotDisplayed()
    }

    @Test
    fun theContentStaysWhereItIsWhileAFolderIsHeldAtTheEdgeOfAPaneOverIt() {
        manyNotes = true
        show(LavaWindowClass(LavaWindowWidthClass.MEDIUM))
        compose.onNodeWithText("Menu").performClick()
        compose.waitForIdle()
        fun holdAtTheBottom(tag: String) {
            start(tag)
            val x = center(tag).x
            compose.onRoot().performTouchInput { moveTo(Offset(x, bottom - 4f)) }
            compose.mainClock.advanceTimeBy(1_500)
            compose.waitForIdle()
            compose.onRoot().performTouchInput { cancel() }
            compose.waitForIdle()
        }
        holdAtTheBottom(AutomationTags.folderItem(3))
        compose.onNodeWithTag("library-entry:folder:1").assertExists()
        compose.onNodeWithTag("home-folder-pane-scrim").performTouchInput { click(centerRight - Offset(8f, 0f)) }
        compose.waitForIdle()
        holdAtTheBottom("library-entry:note:10")
        compose.onNodeWithTag("library-entry:folder:1").assertDoesNotExist()
    }

    @Test
    fun whatIsDraggedIsBesideTheFingerInALanguageWrittenFromTheRight() {
        direction = LayoutDirection.Rtl
        show()
        start("library-entry:note:10")
        listOf(300f, 500f).forEach { x ->
            compose.onRoot().performTouchInput { moveTo(Offset(x, 400f)) }
            compose.waitForIdle()
            assertEquals(x + 12f, compose.onNodeWithTag("library-drag").fetchSemanticsNode().positionInRoot.x, 1f)
        }
        release()
    }

    private fun show(windowClass: LavaWindowClass = LavaWindowClass(LavaWindowWidthClass.EXPANDED)) {
        drag.hierarchy = FolderHierarchy(folders)
        drag.onDrop = { item, target -> drops += item to target }
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                CompositionLocalProvider(LocalLayoutDirection provides direction) { Box(Modifier.fillMaxSize()) {
                    HomeSidebar(
                        folders = folders, selectedFolderId = HOME_FOLDER_ID, windowClass = windowClass, expandedFolderIds = expanded,
                        onFolderExpandedChange = { id, open -> expanded = if (open) expanded + id else expanded - id },
                        paneShown = true, onPaneShownChange = {}, onFolderSelected = { opened += "folder:$it" },
                        folderActions = { listOf(rename("folder:${it.id}")) }, drag = drag,
                    ) { onToggle ->
                        LibraryContent(
                            LibraryContentMode.GRID,
                            folders.filter { it.parentId == null }.map { entry("folder:${it.id}", folder = it) } +
                                (10L..if (manyNotes) 90L else 11L).map { entry("note:$it", note = NoteEntity(id = it, title = "Note $it", folderId = notesIn)) },
                            drag = drag,
                            dragItem = { entry ->
                                entry.folder?.let { LibraryDragItem.Folder(it) } ?: entry.note!!.let { note ->
                                    LibraryDragItem.Notes(selected.orEmpty() + note.id, setOf(notesIn), note.title)
                                }
                            },
                        ) { androidx.compose.material3.TextButton(onClick = { onToggle?.invoke() }) { Text("Menu") } }
                    }
                    if (covered) historyTile.let { tile ->
                        Box(Modifier.offset(tile.left.dp, tile.top.dp).size(tile.width.dp, tile.height.dp).coversLibraryDropTargets(drag))
                    }
                    LibraryDragOverlay(drag) { Offset.Zero }
                } }
            }
        }
        compose.waitForIdle()
    }

    private fun entry(id: String, folder: FolderEntity? = null, note: NoteEntity? = null) = LibraryEntryUiModel(
        id = id, kind = if (folder != null) LibraryEntryKind.FOLDER else LibraryEntryKind.NOTE, title = folder?.name ?: note!!.title,
        createdAt = null, secondaryInfo = null, note = note, folder = folder, contextActions = listOf(rename(id)), onOpen = { opened += id },
        selected = note?.let { selected?.contains(it.id) },
    )

    private fun rename(id: String) = LavaContextAction("rename", "Rename", { menus += id })
    private fun folder(id: Long?) = LibraryDropTarget.Folder(id)
    private fun center(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.center

    private fun drag(from: String, to: String) {
        start(from)
        moveOnto(to)
        release()
    }

    private fun start(tag: String) {
        val at = center(tag)
        compose.onRoot().performTouchInput {
            down(at)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 200)
            moveBy(Offset(0f, 30f))
        }
        compose.waitForIdle()
    }

    private fun moveOnto(tag: String) {
        val at = center(tag)
        compose.onRoot().performTouchInput { moveTo(at) }
        compose.waitForIdle()
    }

    private fun release() {
        compose.onRoot().performTouchInput { up() }
        compose.waitForIdle()
    }
}
