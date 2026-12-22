// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberSearchBarWithGapState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.lavacrafter.notes.app.AppNavigationBarHeight
import com.lavacrafter.notes.app.AppNavigationChrome
import com.lavacrafter.notes.app.AppNavigator
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.app.TopLevel
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.data.LibraryContentMode
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.library.ui.LibrarySort
import com.lavacrafter.notes.library.ui.LibraryTopBar
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the keyboard of the narrow window's search leaves usable. */
@OptIn(ExperimentalMaterial3Api::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w384dp-h832dp-mdpi")
class CompactSearchKeyboardRobolectricTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    /** The bottom bar lies behind the keyboard too: counting it twice would leave a gap above the keyboard. */
    @Test
    fun aScreenAboveTheBottomBarEndsExactlyAtTheKeyboard() {
        lateinit var view: android.view.View
        compose.setContent {
            view = LocalView.current
            LavaNoteTheme(SettingsUiState()) {
                AppNavigationChrome(remember { AppNavigator(TopLevel.Home) }, LavaWindowClass(LavaWindowWidthClass.COMPACT)) {
                    Box(Modifier.fillMaxSize().imePadding()) { Box(Modifier.fillMaxSize().testTag("results")) }
                }
            }
        }
        fun spaceBelowResults(keyboard: Int): Float {
            compose.runOnIdle {
                ViewCompat.dispatchApplyWindowInsets(
                    view.rootView,
                    WindowInsetsCompat.Builder()
                        .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 48))
                        .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, keyboard))
                        .build(),
                )
            }
            compose.waitForIdle()
            val root = compose.onRoot().getUnclippedBoundsInRoot()
            return (root.bottom - compose.onNodeWithTag("results").getUnclippedBoundsInRoot().bottom).value
        }

        assertEquals(AppNavigationBarHeight.value + 48f, spaceBelowResults(keyboard = 0), 0.5f)
        assertEquals(300f, spaceBelowResults(keyboard = 300), 0.5f)
    }

    @Test
    fun openingTheFolderDrawerTakesTheFocusFromTheSearch() {
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                HomeSidebar(
                    folders = emptyList(),
                    selectedFolderId = HOME_FOLDER_ID,
                    windowClass = LavaWindowClass(LavaWindowWidthClass.COMPACT),
                    onFolderSelected = {},
                    onAddFolder = { _, _, _, _ -> },
                    onFolderLongClick = {},
                ) { toggle ->
                    Box(Modifier.fillMaxSize()) {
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
                            onToggleSidebar = toggle,
                        )
                    }
                }
            }
        }
        compose.onNodeWithTag("library-search-input").performClick().assertIsFocused()

        compose.onNodeWithTag(AutomationTags.homeToggleSidebar).performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("home-folder-drawer").assertIsDisplayed()
        compose.onNodeWithTag("library-search-input").assertIsNotFocused()
    }
}
