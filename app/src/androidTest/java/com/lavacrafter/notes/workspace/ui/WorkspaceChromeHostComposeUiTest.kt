package com.lavacrafter.notes.workspace.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import org.junit.Rule
import org.junit.Test

class WorkspaceChromeHostComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun focusChangeRebindsSingleSidebarAndChromeInstance() {
        var focusedPane by mutableStateOf("first")

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    WorkspaceChromeHost(
                        sidebarContent = {
                            Text("sidebar-$focusedPane")
                        },
                        chromeContent = {
                            Text("chrome-$focusedPane")
                            IconButton(onClick = {}) {
                                Icon(Icons.Default.MoreVert, contentDescription = "More options")
                            }
                        },
                    )
                }
            }
        }

        composeRule.onNodeWithText("sidebar-first").assertIsDisplayed()
        composeRule.onNodeWithText("chrome-first").assertIsDisplayed()
        composeRule.onAllNodesWithContentDescription("More options").assertCountEquals(1)

        composeRule.runOnIdle { focusedPane = "second" }

        composeRule.onAllNodesWithText("sidebar-first").assertCountEquals(0)
        composeRule.onAllNodesWithText("chrome-first").assertCountEquals(0)
        composeRule.onNodeWithText("sidebar-second").assertIsDisplayed()
        composeRule.onNodeWithText("chrome-second").assertIsDisplayed()
        composeRule.onAllNodesWithContentDescription("More options").assertCountEquals(1)
    }
}
