// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.workspace.PaneId
import com.lavacrafter.notes.workspace.SplitOrientation
import com.lavacrafter.notes.workspace.TabId
import com.lavacrafter.notes.workspace.WorkspaceId
import com.lavacrafter.notes.workspace.WorkspaceLayoutNode.Pane
import com.lavacrafter.notes.workspace.WorkspaceLayoutNode.Split
import com.lavacrafter.notes.workspace.WorkspaceMetadata
import com.lavacrafter.notes.workspace.WorkspacePaneState
import com.lavacrafter.notes.workspace.WorkspaceState
import com.lavacrafter.notes.workspace.WorkspaceTabState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w384dp-h832dp-mdpi")
class WorkspaceTilesTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val events = mutableListOf<String>()

    @Test
    fun pinnedWorkspacesComeFirstAndEachKindByItsLastSave() {
        val shown = listOf(
            workspace("old", savedAt = 1), workspace("pinned-old", pinned = true, savedAt = 2), workspace("new", savedAt = 9),
            workspace("pinned-new", pinned = true, savedAt = 3), WorkspaceState(workspaceId = WorkspaceId("no-tabs")),
        ).inTileOrder()
        assertEquals(listOf("pinned-new", "pinned-old", "new", "old"), shown.map { it.workspaceId.value })
    }

    @Test
    fun theTimeAWorkspaceWasMadeAtIsNotAName() {
        val madeAt = 1_700_000_000_000L
        fun format(pattern: String): (Long) -> String = { SimpleDateFormat(pattern, Locale.US).format(Date(it)) }
        val english = format("MMM d, yyyy, h:mm:ss a")
        fun name(given: String) = WorkspaceMetadata(name = given, createdAtUtcMillis = madeAt).givenName(english)
        assertNull(name(""))
        assertNull(name(english(madeAt)))
        assertNull("the clock went on to the next second in between", name(english(madeAt - 1_000)))
        assertEquals("Physics", name("Physics"))
        assertEquals("another time is a name", english(madeAt - 60_000), name(english(madeAt - 60_000)))
        val otherLanguage = format("yyyy-MM-dd HH:mm:ss")(madeAt)
        assertEquals("written in another language", otherLanguage, name(otherLanguage))
    }

    @Test
    fun theNotesAreNamedInTheOrderOfThePanesEachOnce() {
        fun tab(id: String, noteId: Long, title: String) = WorkspaceTabState(TabId(id), noteId, title)
        val tabs = listOf(tab("a", 1, "One"), tab("b", 2, "Two"), tab("c", 1, "One"), tab("d", 3, "Three"))
        val left = PaneId("left")
        val right = PaneId("right")
        val state = WorkspaceState(
            tabs = tabs.associateBy { it.tabId },
            panes = mapOf(
                left to WorkspacePaneState(left, listOf(TabId("a"), TabId("c"))),
                right to WorkspacePaneState(right, listOf(TabId("d"), TabId("b"))),
            ),
            layout = Split(SplitOrientation.Horizontal, 0.5f, Pane(right), Pane(left)),
        )
        assertEquals(listOf("Three", "Two", "One"), state.noteTitles())
    }

    @Test
    fun thePictureHasThePanesInTheirPlaces() {
        fun pane(id: String) = Pane(PaneId(id))
        val layout = Split(SplitOrientation.Horizontal, 0.25f, pane("a"), Split(SplitOrientation.Vertical, 0.5f, pane("b"), pane("c")))
        assertEquals(listOf(Rect(0f, 0f, 0.25f, 1f), Rect(0.25f, 0f, 1f, 0.5f), Rect(0.25f, 0.5f, 1f, 1f)), paneRects(layout))
    }

    @Test
    fun aTileOpensOnATapAndItsMenuByTouchMouseAndKeyboard() {
        lateinit var inputMode: InputModeManager
        show(workspace("w", name = "Physics"), workspace("p", pinned = true)) { inputMode = it }
        val tile = tile("w")
        compose.onNodeWithTag(tile).performClick()
        assertTaken("open w")
        compose.onNodeWithTag(tile).performTouchInput { longClick() }
        choose("rename")
        assertTaken("rename w")
        compose.onNodeWithTag(tile).performMouseInput { rightClick() }
        choose("pin")
        assertTaken("pin w true")
        compose.runOnIdle { inputMode.requestInputMode(InputMode.Keyboard) }
        val target = compose.onNode(hasAnyAncestor(hasTestTag(tile)) and isFocusable(), useUnmergedTree = true)
        target.requestFocus()
        target.performKeyInput { pressKey(Key.Menu) }
        choose("delete")
        assertTaken("delete w")
        compose.onNodeWithTag(tile("p")).performTouchInput { longClick() }
        choose("pin")
        assertTaken("pin p false")
    }

    @Test
    fun aTileIsLowAndALongNameDoesNotMakeItWiderThanAPhone() {
        show(workspace("w", title = "A very long title of a note that goes on and on and on"), workspace("short", title = "One"))
        val (long, short) = listOf("w", "short").map { compose.onNodeWithTag(tile(it)).getUnclippedBoundsInRoot() }
        assertEquals(56f, (long.bottom - long.top).value, 1f)
        assertEquals(240f, (long.right - long.left).value, 1f)
        assertTrue("$short", short.right - short.left < 160.dp)
        compose.onNodeWithText("One").assertExists()
        compose.onAllNodes(hasText("1 tab"), useUnmergedTree = true).assertCountEquals(2)
        compose.onAllNodesWithTag("workspace-tiles").assertCountEquals(1)
    }

    @Test
    fun aTitleWiderThanCanBeMeasuredIsCut() {
        show(workspace("w", title = "W".repeat(40_000)))
        val tile = compose.onNodeWithTag(tile("w")).getUnclippedBoundsInRoot()
        assertEquals(240f, (tile.right - tile.left).value, 1f)
    }

    @Test
    fun aWorkspaceThatIsPinnedIsShownFirst() {
        val ids = listOf("a", "b", "c", "d", "e", "f")
        val shown = mutableStateOf(ids.map { workspace(it, title = "The notes of workspace $it") })
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) { Box(Modifier.width(384.dp)) { WorkspaceTiles(shown.value, {}, { _, _ -> }, {}, {}) } }
        }
        compose.onNodeWithTag(tile("b")).assertIsDisplayed()
        shown.value = shown.value.sortedBy { it.workspaceId.value != "b" }
        compose.waitForIdle()
        assertEquals(16f, compose.onNodeWithTag(tile("b")).getUnclippedBoundsInRoot().left.value, 1f)
    }

    private fun tile(id: String) = "workspace-card:$id"

    private fun choose(item: String) = compose.onNodeWithTag("lava-menu-item:$item", useUnmergedTree = true).performClick()

    private fun assertTaken(event: String) {
        compose.waitForIdle()
        assertEquals(listOf(event), events)
        events.clear()
    }

    private fun show(vararg workspaces: WorkspaceState, inputMode: (InputModeManager) -> Unit = {}) = compose.setContent {
        inputMode(LocalInputModeManager.current)
        LavaNoteTheme(SettingsUiState()) {
            Box(Modifier.width(384.dp)) {
                WorkspaceTiles(
                    workspaces.toList(),
                    onOpen = { events += "open ${it.value}" },
                    onSetPinned = { id, pinned -> events += "pin ${id.value} $pinned" },
                    onRename = { events += "rename ${it.workspaceId.value}" },
                    onDelete = { events += "delete ${it.value}" },
                )
            }
        }
    }

    private fun workspace(id: String, name: String = "", title: String = "Note $id", pinned: Boolean = false, savedAt: Long = 0): WorkspaceState {
        val tab = WorkspaceTabState(TabId("tab-$id"), 1L, title)
        return WorkspaceState(
            workspaceId = WorkspaceId(id),
            metadata = WorkspaceMetadata(name = name, isPinned = pinned, updatedAtUtcMillis = savedAt),
            tabs = mapOf(tab.tabId to tab),
        )
    }
}
