package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.lavacrafter.notes.app.LavaNoteTheme
import org.junit.Rule
import org.junit.Test

class SettingsComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun backupSettingsShowsBusyStatusAndDisablesActions() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                BackupSettingsGroup(
                    uiState = BackupUiState(isBusy = true, statusMessage = "Export in progress..."),
                    suggestedFileName = { "backup.zip" },
                    onExport = {},
                    onImport = {},
                )
            }
        }

        composeRule.onNodeWithText("Backup").assertIsDisplayed()
        composeRule.onNodeWithText("Export Note Library").assertIsNotEnabled()
        composeRule.onNodeWithText("Import Note Library").assertIsNotEnabled()
        composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertIsDisplayed()
        composeRule.onNodeWithText("Export in progress...").assertIsDisplayed()
    }

    @Test
    fun backupSettingsEnablesActionsAndShowsCompletionStatus() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                BackupSettingsGroup(
                    uiState = BackupUiState(statusMessage = "Exported 1 notes and 0 folders."),
                    suggestedFileName = { "backup.zip" },
                    onExport = {},
                    onImport = {},
                )
            }
        }

        composeRule.onNodeWithText("Export Note Library").assertIsEnabled()
        composeRule.onNodeWithText("Import Note Library").assertIsEnabled()
        composeRule.onNodeWithText("Exported 1 notes and 0 folders.").assertIsDisplayed()
    }
}
