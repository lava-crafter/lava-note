// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import android.content.pm.ActivityInfo
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.ui.design.component.LavaFabMenu
import com.lavacrafter.notes.ui.design.component.LavaFabMenuAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The real keyboard over the panel of a new note, and the create menu in the window as it is held. */
class NewNoteKeyboardDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun theNameAndTheButtonsAreAboveTheKeyboard() = nameAndButtonsAboveTheKeyboard()

    @Test
    fun onItsSideTheNameAndTheButtonsAreAboveTheKeyboard() {
        turnOnItsSide()
        nameAndButtonsAboveTheKeyboard()
    }

    private fun nameAndButtonsAboveTheKeyboard() {
        val titles = mutableListOf<String>()
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    NewNotePanel(true, NewNoteFormState(NotePageDefaults()), "Home", {}, {}) { title, _, _ -> titles += title }
                }
            }
        }
        compose.onNodeWithTag("new-note-name").performClick()
        compose.waitUntil(5_000) { keyboardHeight() > 0 }
        // Its slide in moves the panel along.
        var last = -1
        compose.waitUntil(5_000) { keyboardHeight().let { height -> (height == last).also { last = height; Thread.sleep(150) } } }
        compose.waitForIdle()
        val keyboardTop = compose.runOnUiThread { compose.activity.window.decorView.height } - keyboardHeight()
        compose.onNodeWithTag("new-note-name").assertIsDisplayed().performTextInput("Lecture 3")
        val name = bottomOnScreen("new-note-name")
        compose.onNodeWithTag("new-note-create").let { create -> runCatching { create.performScrollTo() }; create.assertIsDisplayed() }
        val create = bottomOnScreen("new-note-create")
        Log.i("NewNotePlacement", "window=${compose.runOnUiThread { compose.activity.window.decorView.run { "${width}x$height" } }} keyboardTop=$keyboardTop name=$name create=$create")
        assertTrue("the name ends at $name, the keyboard starts at $keyboardTop", name <= keyboardTop)
        assertTrue("Create ends at $create, the keyboard starts at $keyboardTop", create <= keyboardTop)
        compose.onNodeWithTag("new-note-create").performClick()
        compose.waitForIdle()
        assertEquals(listOf("Lecture 3"), titles)
    }

    @Test
    fun everyItemOfTheCreateMenuCanBePressed() = pressEveryItemOfTheCreateMenu()

    @Test
    fun onItsSideEveryItemOfTheCreateMenuCanBePressed() {
        turnOnItsSide()
        pressEveryItemOfTheCreateMenu()
    }

    private fun pressEveryItemOfTheCreateMenu() {
        var expanded by mutableStateOf(false)
        val pressed = mutableListOf<String>()
        val names = listOf("New note with", "New folder", "Import PDF")
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                // The title takes the upper edge of the screen.
                Box(Modifier.fillMaxSize().safeDrawingPadding().padding(top = 64.dp)) {
                    LavaFabMenu(
                        expanded = expanded, onExpandedChange = { expanded = it },
                        actions = names.map { LavaFabMenuAction(it, it, Icons.Default.Add, { pressed += it }) },
                        fabContentDescription = "More", expandedStateDescription = "Open", collapsedStateDescription = "Closed", fabTestTag = "more",
                        primary = LavaFabMenuAction("create", "New note", Icons.Default.Add, { pressed += "create" }, modifier = Modifier.testTag("create")),
                        modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                    )
                }
            }
        }
        names.forEach { name ->
            compose.onNodeWithTag("more").performClick()
            compose.waitForIdle()
            compose.onNodeWithText(name).assertIsDisplayed().performTouchInput {
                // Near the end, where the buttons are, and still inside the round corner.
                click(bottomRight - Offset(24.dp.toPx(), 10.dp.toPx()))
            }
            compose.waitForIdle()
            assertEquals(name, pressed.lastOrNull())
        }
        assertEquals(names, pressed)
    }

    /** Asks for it as an app does; the settings of the device stay as they are. */
    private fun turnOnItsSide() {
        compose.runOnUiThread { compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        compose.waitUntil(10_000) { compose.runOnUiThread { compose.activity.window.decorView.run { width > height } } }
    }

    private fun keyboardHeight(): Int = compose.runOnUiThread {
        ViewCompat.getRootWindowInsets(compose.activity.window.decorView)?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
    }

    private fun bottomOnScreen(tag: String): Float = compose.onNodeWithTag(tag).fetchSemanticsNode().let { it.positionOnScreen.y + it.size.height }
}
