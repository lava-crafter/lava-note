// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.PageBackgroundData
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.ui.design.component.LavaFabMenu
import com.lavacrafter.notes.ui.design.component.LavaFabMenuAction
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Making a note: the buttons, its automatic name, and the form for those who want to choose. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w384dp-h800dp-mdpi")
class NewNoteRobolectricTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private data class Created(val title: String, val paper: NotePageDefaults, val keep: Boolean)

    private val a4 = NotePageDefaults(PageSizeData(794f, 1123f), PageBackgroundData(kind = PageBackgroundKind.BLANK))
    private val created = mutableListOf<Created>()

    @Test
    fun theLargeButtonActsAtOnceAndTheSmallOneOpensTheMenu() {
        var expanded by mutableStateOf(false)
        val pressed = mutableListOf<String>()
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    LavaFabMenu(
                        expanded = expanded, onExpandedChange = { expanded = it },
                        actions = listOf(LavaFabMenuAction("folder", "New folder", Icons.Default.Add, { pressed += "folder" }, modifier = Modifier.testTag("folder"))),
                        fabContentDescription = "More", expandedStateDescription = "Open", collapsedStateDescription = "Closed", fabTestTag = "more",
                        primary = LavaFabMenuAction("create", "New note", Icons.Default.Add, { pressed += "create" }, modifier = Modifier.testTag("create")),
                    )
                }
            }
        }
        compose.onNodeWithTag("create").performClick()
        assertEquals(listOf("create"), pressed)
        compose.onNodeWithTag("more").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("folder").assertIsDisplayed().performClick()
        assertEquals(listOf("create", "folder"), pressed)
        assertEquals(false, expanded)
    }

    @Test
    fun theAutomaticNameIsTheDateAndTime() {
        val date = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 23, 23, 19, 0) }.time
        val title = newNoteTitle(compose.activity, date)
        assertTrue(title, title.contains("Dec 23") && title.contains("19"))
    }

    @Test
    fun theFormStartsWithTheSettingsAndNeedsNoName() {
        showForm()
        compose.onNodeWithTag(AutomationTags.canvasPageDefaultsTemplate("blank")).assertIsSelected()
        compose.onNodeWithTag("paper-size:a4").assertIsSelected()
        compose.onNodeWithTag("new-note-create").performClick()
        assertEquals(listOf(Created("", a4, keep = false)), created)
    }

    @Test
    fun whatIsChosenIsMade() {
        showForm()
        compose.onNodeWithTag("new-note-name").performTextInput("  Lecture 3 ")
        compose.onNodeWithTag(AutomationTags.canvasPageDefaultsTemplate("lined")).performScrollTo().performClick()
        compose.onNodeWithTag("paper-size:us_letter").performScrollTo().performClick()
        compose.onNodeWithTag("paper-orientation:landscape").performScrollTo().performClick()
        compose.onNodeWithTag("paper-advanced").performScrollTo().performClick()
        compose.onNodeWithTag("paper-spacing:26").performScrollTo().performClick()
        compose.onNodeWithText("7 mm").assertIsSelected()
        compose.onNodeWithTag("new-note-keep-paper").performScrollTo().performClick()
        compose.onNodeWithTag("new-note-create").performClick()
        val paper = NotePageDefaults(PageSizeData(1056f, 816f), PageBackgroundData(PageBackgroundKind.LINED, params = mapOf("spacingPx" to "26.0")))
        assertEquals(listOf(Created("Lecture 3", paper, keep = true)), created)
    }

    @Test
    fun onesOwnSizeIsCheckedAndCannotBecomeTheDefault() {
        showForm()
        compose.onNodeWithTag("paper-size:custom").performScrollTo().performClick()
        compose.onNodeWithTag("paper-width").performScrollTo().performTextReplacement("0")
        compose.onNodeWithTag("new-note-create").assertIsNotEnabled()
        compose.onNodeWithTag("paper-width").performTextReplacement("500")
        compose.onNodeWithTag("new-note-keep-paper").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("new-note-create").assertIsEnabled().performClick()
        assertEquals(PageSizeData(500f, 1123f), created.single().paper.defaultPageSize)
        assertEquals(false, created.single().keep)
    }

    /** In a phone's sheet; the buttons stay in sight while the rest scrolls. */
    private fun showForm() {
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Column(Modifier.width(384.dp).height(560.dp)) {
                    NewNoteForm(a4, "Physics", onChooseFolder = {}, onDismiss = {}) { title, paper, keep -> created += Created(title, paper, keep) }
                }
            }
        }
        compose.onNodeWithTag("new-note-create").assertIsDisplayed()
    }
}
