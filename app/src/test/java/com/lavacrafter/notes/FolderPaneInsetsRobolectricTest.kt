// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1200dp-h800dp-mdpi")
class FolderPaneInsetsRobolectricTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    /** Three-button navigation covers 48dp at the bottom, where Trash is. */
    @Test
    fun thePermanentPaneKeepsItsItemsClearOfTheSystemBars() {
        lateinit var view: android.view.View
        compose.setContent {
            view = LocalView.current
            LavaNoteTheme(SettingsUiState()) {
                HomeSidebar(
                    folders = emptyList(),
                    selectedFolderId = HOME_FOLDER_ID,
                    windowClass = LavaWindowClass(LavaWindowWidthClass.EXPANDED),
                    onFolderSelected = {},
                    expandedFolderIds = emptySet(),
                    onFolderExpandedChange = { _, _ -> },
                    paneShown = true,
                    onPaneShownChange = {},
                    onFolderLongClick = {},
                ) {}
            }
        }
        compose.runOnIdle {
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 32, 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 48))
                .build()
            ViewCompat.dispatchApplyWindowInsets(view.rootView, insets)
        }
        compose.waitForIdle()

        val root = compose.onRoot().getUnclippedBoundsInRoot()
        val trash = compose.onNodeWithTag("home-scope-trash").getUnclippedBoundsInRoot()
        val home = compose.onNodeWithTag(AutomationTags.homeFolder).getUnclippedBoundsInRoot()
        assertTrue("trash $trash in $root", trash.bottom <= root.bottom - 48.dp)
        assertTrue("home $home", home.top >= 32.dp)
    }
}
