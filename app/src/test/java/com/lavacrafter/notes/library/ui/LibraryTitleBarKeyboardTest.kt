// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.lavacrafter.notes.data.ColorFamily
import com.lavacrafter.notes.data.LibraryContentMode
import com.lavacrafter.notes.data.LibrarySort
import com.lavacrafter.notes.data.UiShapeProfile
import com.lavacrafter.notes.ui.design.LavaTheme
import com.lavacrafter.notes.ui.design.lavaColorScheme
import com.lavacrafter.notes.ui.design.lavaThemeProfile
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The title bar is typed in itself. Material's collapsed search bar never asks for the
 * keyboard, because it leaves that to an expanded one.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w384dp-h832dp-xxhdpi")
class LibraryTitleBarKeyboardTest {
    @get:Rule
    val compose = createComposeRule()

    private var keyboardRequests = 0
    private var query = ""
    private val queryState = TextFieldState()

    private fun show(onToggleSidebar: (() -> Unit)?) {
        compose.setContent {
            LavaTheme(lavaColorScheme(false, ColorFamily.ORANGE), lavaThemeProfile(UiShapeProfile.EXPRESSIVE)) {
                InterceptPlatformTextInput(
                    interceptor = { _, _ ->
                        keyboardRequests++
                        awaitCancellation()
                    },
                ) {
                    Box(Modifier.fillMaxSize()) {
                        var searching by remember { mutableStateOf(false) }
                        LibraryTitleBar(
                            title = "Home",
                            queryState = queryState,
                            searching = searching,
                            onSearchingChange = { searching = it },
                            searchPlaceholder = "Search notes",
                            onQueryChange = { query = it },
                            mode = LibraryContentMode.GRID,
                            onModeChange = {},
                            sort = LibrarySort.NAME,
                            onSortChange = {},
                            onToggleSidebar = onToggleSidebar,
                            onOpenSettings = {},
                        )
                    }
                }
            }
        }
    }

    private fun tapAndType() {
        compose.onNodeWithTag("library-action-search").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("library-search-input").assertIsFocused()
        assertTrue("the keyboard was not asked for", keyboardRequests > 0)
        compose.onNodeWithTag("library-search-input").performTextInput("plan")
        compose.runOnIdle { assertEquals("plan", query) }
        compose.onNodeWithTag("library-search-input").assertIsFocused()
    }

    @Test
    fun tappingTheSearchInANarrowHomeOpensTheKeyboard() {
        show(onToggleSidebar = {})
        tapAndType()
    }

    @Test
    fun tappingTheSearchInANarrowRecentOpensTheKeyboard() {
        show(onToggleSidebar = null)
        tapAndType()
    }
}
