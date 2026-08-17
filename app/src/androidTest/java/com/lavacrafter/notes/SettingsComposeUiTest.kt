package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DoNotTouch
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.app.AppContainer
import com.lavacrafter.notes.data.ToolbarDockPolicy
import com.lavacrafter.notes.data.UiShapeProfile
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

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
        composeRule.onNodeWithTag(AutomationTags.settingsExportBackup).assertIsNotEnabled()
        composeRule.onNodeWithTag(AutomationTags.settingsImportBackup).assertIsNotEnabled()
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
        composeRule.onNodeWithTag(AutomationTags.settingsExportBackup).assertIsEnabled()
        composeRule.onNodeWithTag(AutomationTags.settingsImportBackup).assertIsEnabled()
        composeRule.onNodeWithText("Exported 1 notes and 0 folders.").assertIsDisplayed()
    }

    @Test
    fun adaptiveSettingsPersistShapeAndToolbarDockPolicy() {
        val container = AppContainer(composeRule.activity.applicationContext)
        val preferences = container.appPreferences
        runBlocking {
            preferences.setUiShapeProfile(UiShapeProfile.EXPRESSIVE)
            preferences.setToolbarDockPolicy(ToolbarDockPolicy.DISABLED)
            preferences.setStylusOnly(false)
        }
        val settingsViewModel = SettingsViewModel(preferences)
        val backupViewModel = container.viewModelFactory.create(BackupViewModel::class.java)

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                SettingsMainScreen(
                    onNavigateBack = {},
                    onNavigateToToolbarCustomization = {},
                    viewModel = settingsViewModel,
                    backupViewModel = backupViewModel,
                    windowClass = LavaWindowClass(LavaWindowWidthClass.EXPANDED),
                )
            }
        }

        composeRule.onNodeWithTag(AutomationTags.settingsCategoryDisplay).performClick()
        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.settings_shape_square),
        )
            .assertHasClickAction()
            .assertIsNotSelected()
            .performSemanticsAction(SemanticsActions.OnClick) { action ->
                assertTrue("Square action must invoke its selection callback", action())
            }
        composeRule.waitUntil(5_000) {
            runBlocking { preferences.uiShapeProfile.first() == UiShapeProfile.SQUARE }
        }
        composeRule.onNodeWithTag(AutomationTags.settingsDarkMode).performClick()
        composeRule.waitUntil(5_000) {
            runBlocking {
                preferences.isDarkMode.first() && !preferences.isStylusOnly.first()
            }
        }

        composeRule.onNodeWithTag(AutomationTags.settingsCategoryToolbar).performClick()
        composeRule.onNodeWithTag(AutomationTags.settingsToolbarDocking).performClick()
        composeRule.waitUntil(5_000) {
            runBlocking { preferences.toolbarDockPolicy.first() == ToolbarDockPolicy.AUTO_EDGE }
        }
    }

    @Test
    fun settingsSwitchExposesLabelRoleAndClickAction() {
        var checked = false

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                SettingsSwitchItem(
                    title = "Stylus only",
                    description = "Prevent finger drawing",
                    icon = Icons.Default.DoNotTouch,
                    checked = checked,
                    onCheckedChange = { checked = it },
                )
            }
        }

        val switch = composeRule.onNodeWithContentDescription("Stylus only")
        switch.assertHasClickAction()
        assertEquals(Role.Switch, switch.fetchSemanticsNode().config[SemanticsProperties.Role])
        switch.performClick()
        composeRule.runOnIdle { assertEquals(true, checked) }
    }
}
