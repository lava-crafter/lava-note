// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a tap does in the folder tree, and which rows it shows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1200dp-h800dp-mdpi")
class FolderPaneRobolectricTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var selected by mutableStateOf<Long?>(HOME_FOLDER_ID)
    private var expanded by mutableStateOf<Set<Long>?>(emptySet())
    private val opened = mutableListOf<Long?>()
    private val longPressed = mutableListOf<Long>()
    private val tree = listOf(
        FolderEntity(id = 1, name = "Root A"),
        FolderEntity(id = 2, name = "Child", parentId = 1),
        FolderEntity(id = 3, name = "Root B"),
    )

    @Test
    fun aTapOpensAndExpandsAndASecondTapOnlyCollapses() {
        showPane(tree)
        assertListed(1, 3)

        row(1).performClick()
        assertListed(1, 2, 3)
        assertEquals(listOf<Long?>(1L), opened)

        row(1).performClick()
        assertListed(1, 3)
        row(1).performClick()
        assertListed(1, 2, 3)
        assertEquals("the open folder is not opened again", listOf<Long?>(1L), opened)
    }

    @Test
    fun openingAnExpandedFolderLeavesItExpanded() {
        expanded = setOf(1)
        showPane(tree)
        row(1).performClick()
        assertListed(1, 2, 3)
    }

    @Test
    fun theArrowOnlyExpandsAndALongPressOnlyAsksForTheActions() {
        showPane(tree)
        compose.onNodeWithContentDescription("Expand Root A").performClick()
        assertListed(1, 2, 3)
        row(3).performTouchInput { longClick() }
        compose.waitForIdle()
        assertEquals(emptyList<Long?>(), opened)
        assertEquals(listOf(3L), longPressed)
        val arrow = compose.onNodeWithContentDescription("Collapse Root A").getUnclippedBoundsInRoot()
        assertTrue("$arrow", arrow.right - arrow.left >= 48.dp && arrow.bottom - arrow.top >= 48.dp)
    }

    @Test
    fun aFolderOpenedElsewhereIsScrolledIntoViewOnceItsRowIsThere() {
        showPane((1L..40L).map { FolderEntity(id = it, name = "Folder ${100 + it}") } + FolderEntity(id = 50, name = "Deep", parentId = 40))
        compose.onAllNodesWithTag(AutomationTags.folderItem(50)).assertCountEquals(0)

        compose.runOnIdle { selected = 50 }
        compose.waitForIdle()
        compose.runOnIdle { expanded = setOf(40) }
        compose.waitForIdle()
        row(50).assertIsDisplayed()

        // Collapsing the folder above it stays possible.
        compose.onNodeWithContentDescription("Collapse Folder 140").performClick()
        compose.onAllNodesWithTag(AutomationTags.folderItem(50)).assertCountEquals(0)
    }

    @Test
    fun theOpenFolderIsScrolledIntoViewOnlyWhenTheExpandedFoldersAreRead() {
        expanded = null
        selected = 50
        showPane(
            listOf(FolderEntity(id = 1, name = "A")) + (2L..40L).map { FolderEntity(id = it, name = "Sub ${100 + it}", parentId = 1) } +
                FolderEntity(id = 50, name = "B"),
        )
        compose.waitForIdle()
        compose.runOnIdle { expanded = setOf(1) }
        compose.waitForIdle()
        row(50).assertIsDisplayed()
    }

    @Test
    fun aTapOnTheOpenFolderWithoutSubfoldersIsReportedSoTheDrawerCanClose() {
        selected = 3
        showPane(tree)
        row(3).performClick()
        compose.runOnIdle { assertEquals(listOf<Long?>(3L), opened) }
    }

    @Test
    fun theMenuButtonShowsThePaneBeforeItsSettingIsRead() {
        val asked = mutableListOf<Boolean>()
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                HomeSidebar(
                    folders = tree, selectedFolderId = HOME_FOLDER_ID, windowClass = LavaWindowClass(LavaWindowWidthClass.EXPANDED),
                    expandedFolderIds = null, onFolderExpandedChange = { _, _ -> },
                    paneShown = null, onPaneShownChange = { asked += it },
                    onFolderSelected = {}, onFolderLongClick = {},
                ) { toggle -> Button(onClick = { toggle?.invoke() }) { Text("Toggle") } }
            }
        }
        compose.onNodeWithText("Toggle").performClick()
        compose.runOnIdle { assertEquals(listOf(true), asked) }
    }

    @Test
    fun aWideWindowHidesAndShowsThePane() {
        var shown by mutableStateOf<Boolean?>(null)
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                HomeSidebar(
                    folders = tree, selectedFolderId = HOME_FOLDER_ID, windowClass = LavaWindowClass(LavaWindowWidthClass.EXPANDED),
                    expandedFolderIds = emptySet(), onFolderExpandedChange = { _, _ -> },
                    paneShown = shown, onPaneShownChange = { shown = it },
                    onFolderSelected = {}, onFolderLongClick = {},
                ) { toggle -> Button(onClick = { toggle?.invoke() }) { Text("Toggle") } }
            }
        }
        fun assertPanes(count: Int) = compose.onAllNodesWithTag("home-folder-pane").assertCountEquals(count)
        assertPanes(0)
        compose.runOnIdle { shown = true }
        assertPanes(1)
        compose.onNodeWithText("Toggle").performClick()
        assertPanes(0)
        assertEquals(false, shown)
        compose.onNodeWithText("Toggle").performClick()
        assertPanes(1)
    }

    private fun row(id: Long) = compose.onNodeWithTag(AutomationTags.folderItem(id))

    private fun assertListed(vararg ids: Long) {
        compose.waitForIdle()
        tree.forEach { compose.onAllNodesWithTag(AutomationTags.folderItem(it.id)).assertCountEquals(if (it.id in ids) 1 else 0) }
    }

    private fun showPane(folders: List<FolderEntity>) = compose.setContent {
        LavaNoteTheme(SettingsUiState()) {
            Box(Modifier.fillMaxSize()) {
                FolderPane(
                    folders = folders,
                    selectedFolderId = selected,
                    expandedFolderIds = expanded,
                    onFolderExpandedChange = { id, open -> expanded = expanded.orEmpty().let { if (open) it + id else it - id } },
                    onFolderSelected = { opened += it; selected = it },
                    onFolderLongClick = { longPressed += it.id },
                    modifier = Modifier.width(260.dp).height(600.dp),
                )
            }
        }
    }
}
