// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DoNotTouch
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.app.AppContainer
import com.lavacrafter.notes.data.ColorFamily
import com.lavacrafter.notes.data.HomeLanding
import com.lavacrafter.notes.data.ThemeMode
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
                Box(
                    modifier = Modifier
                        .requiredWidth(720.dp)
                        .fillMaxHeight(),
                ) {
                    SettingsMainScreen(
                        onNavigateBack = {},
                        onNavigateToToolbarCustomization = {},
                        viewModel = settingsViewModel,
                        backupViewModel = backupViewModel,
                        windowClass = LavaWindowClass(LavaWindowWidthClass.EXPANDED),
                    )
                }
            }
        }

        clickTaggedAction(AutomationTags.settingsCategoryDisplay)
        waitForContentDescription(composeRule.activity.getString(R.string.settings_shape_square))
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
        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.settings_theme_dark),
        )
            .assertHasClickAction()
            .performSemanticsAction(SemanticsActions.OnClick) { action ->
                assertTrue("Dark action must invoke its selection callback", action())
            }
        composeRule.waitUntil(5_000) {
            runBlocking {
                preferences.themeMode.first() == ThemeMode.DARK && !preferences.isStylusOnly.first()
            }
        }

        clickTaggedAction(AutomationTags.settingsCategoryToolbar)
        waitForTag(AutomationTags.settingsToolbarDocking)
        clickTaggedAction(AutomationTags.settingsToolbarDocking)
        composeRule.waitUntil(5_000) {
            runBlocking { preferences.toolbarDockPolicy.first() == ToolbarDockPolicy.AUTO_EDGE }
        }
    }

    @Test
    fun displaySettingsPersistDefaultStartPage() {
        val container = AppContainer(composeRule.activity.applicationContext)
        val preferences = container.appPreferences
        runBlocking { preferences.setHomeLanding(HomeLanding.HOME_FOLDER) }
        val activeSettingsViewModel = mutableStateOf(SettingsViewModel(preferences))
        val backupViewModel = container.viewModelFactory.create(BackupViewModel::class.java)

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(
                    modifier = Modifier
                        .requiredWidth(720.dp)
                        .fillMaxHeight(),
                ) {
                    SettingsMainScreen(
                        onNavigateBack = {},
                        onNavigateToToolbarCustomization = {},
                        viewModel = activeSettingsViewModel.value,
                        backupViewModel = backupViewModel,
                        windowClass = LavaWindowClass(LavaWindowWidthClass.EXPANDED),
                    )
                }
            }
        }

        clickTaggedAction(AutomationTags.settingsCategoryDisplay)
        waitForContentDescription(composeRule.activity.getString(R.string.settings_default_home_folder))
        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.settings_default_home_folder),
        ).assertIsSelected()
        clickContentDescriptionAction(composeRule.activity.getString(R.string.settings_default_home_all_notes))
        composeRule.waitUntil(5_000) {
            runBlocking { preferences.homeLanding.first() == HomeLanding.ALL_NOTES }
        }
        composeRule.onNodeWithTag(AutomationTags.settingsHomeLanding).assertIsDisplayed()

        clickContentDescriptionAction(composeRule.activity.getString(R.string.settings_default_home_recent_notes))
        composeRule.waitUntil(5_000) {
            runBlocking { preferences.homeLanding.first() == HomeLanding.RECENT_NOTES }
        }
        assertEquals(
            HomeLanding.RECENT_NOTES,
            runBlocking { AppContainer(composeRule.activity.applicationContext).appPreferences.homeLanding.first() },
        )

        composeRule.runOnIdle {
            activeSettingsViewModel.value = SettingsViewModel(preferences)
        }
        composeRule.waitUntil(5_000) {
            try {
                composeRule.onNodeWithContentDescription(
                    composeRule.activity.getString(R.string.settings_default_home_recent_notes),
                ).assertIsSelected()
                true
            } catch (_: AssertionError) {
                false
            }
        }
    }

    @Test
    fun settingsUsesActualAvailableWidthAt720Boundary() {
        val hostWidth = setSettingsContent(width = 719.dp)
        composeRule.onAllNodesWithTag(AutomationTags.settingsCategoryDisplay).assertCountEquals(0)

        composeRule.runOnIdle { hostWidth.value = 720.dp }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AutomationTags.settingsCategoryDisplay).assertIsDisplayed()
    }

    @Test
    fun settingsWidthMatrixKeepsWideBodyCappedAndInBounds() {
        val hostWidth = setSettingsContent(width = 320.dp)
        listOf(320, 360, 400, 600, 719, 720, 840, 1200, 1600).forEach { width ->
            composeRule.runOnIdle { hostWidth.value = width.dp }
            composeRule.waitForIdle()
            val twoPane = width >= 720
            if (twoPane) {
                composeRule.onNodeWithTag(AutomationTags.settingsCategoryDisplay).assertExists()
                val host = composeRule.onNodeWithTag("settings-test-host").getUnclippedBoundsInRoot()
                val body = composeRule.onNodeWithTag("settings-content-body").getUnclippedBoundsInRoot()
                val density = composeRule.activity.resources.displayMetrics.density
                val tolerancePx = density // 1dp tolerance for pixel bounds.
                val bodyWidthDp = (body.right.value - body.left.value) / density
                assertTrue("settings body exceeds cap at $width", bodyWidthDp <= 760f + 1f)
                assertTrue("settings body leaves host at $width", body.left.value >= host.left.value - tolerancePx)
                assertTrue("settings body leaves host at $width", body.right.value <= host.right.value + tolerancePx)
            } else {
                composeRule.onAllNodesWithTag(AutomationTags.settingsCategoryDisplay).assertCountEquals(0)
                composeRule.onAllNodesWithTag("settings-content-body").assertCountEquals(0)
            }
        }
    }

    @Test
    fun compactAccentOptionsKeepTouchTargetsAndSelectionSemantics() {
        setSettingsContent(width = 320.dp)
        scrollCompactSettingsToDisplay()

        val colorResources = listOf(
            R.string.settings_color_orange,
            R.string.settings_color_blue,
            R.string.settings_color_purple,
            R.string.settings_color_green,
        )
        colorResources.forEach { resourceId ->
            val option = composeRule.onNodeWithContentDescription(composeRule.activity.getString(resourceId))
                .assertIsDisplayed()
                .assertHasClickAction()
            if (resourceId == R.string.settings_color_blue) {
                option.assertIsSelected()
            } else {
                option.assertIsNotSelected()
            }
            val bounds = option.getUnclippedBoundsInRoot()
            assertEquals(48f, (bounds.right - bounds.left).value, 0.5f)
            assertEquals(48f, (bounds.bottom - bounds.top).value, 0.5f)
        }
    }

    @Test
    fun compactAccentTargetsStayFullSizeAtIncreasedFontScale() {
        setSettingsContent(width = 320.dp, fontScale = 1.5f)
        scrollCompactSettingsToDisplay()

        val blue = composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.settings_color_blue),
        ).assertIsDisplayed()
        val bounds = blue.getUnclippedBoundsInRoot()
        assertEquals(48f, (bounds.right - bounds.left).value, 0.5f)
        assertEquals(48f, (bounds.bottom - bounds.top).value, 0.5f)
    }

    @Test
    fun settingsSwitchExposesLabelRoleAndClickAction() {
        var checked by mutableStateOf(false)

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
        assertEquals(
            ToggleableState.Off,
            switch.fetchSemanticsNode().config[SemanticsProperties.ToggleableState],
        )
        composeRule.onAllNodes(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch),
            useUnmergedTree = true,
        ).assertCountEquals(1)
        composeRule.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick),
            useUnmergedTree = true,
        ).assertCountEquals(1)
        switch.performClick()
        composeRule.runOnIdle { assertEquals(true, checked) }
        assertEquals(
            ToggleableState.On,
            composeRule.onNodeWithContentDescription("Stylus only")
                .fetchSemanticsNode().config[SemanticsProperties.ToggleableState],
        )
    }

    private fun setSettingsContent(width: Dp, fontScale: Float = 1f): MutableState<Dp> {
        val container = AppContainer(composeRule.activity.applicationContext)
        runBlocking { container.appPreferences.setColorFamily(ColorFamily.BLUE) }
        val settingsViewModel = SettingsViewModel(container.appPreferences)
        val backupViewModel = container.viewModelFactory.create(BackupViewModel::class.java)
        val hostWidth = mutableStateOf(width)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale),
            ) {
                Box(
                    modifier = Modifier
                        .requiredWidth(hostWidth.value)
                        .fillMaxHeight()
                        .testTag("settings-test-host"),
                ) {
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
            }
        }
        composeRule.waitForIdle()
        return hostWidth
    }

    private fun clickTaggedAction(tag: String) {
        waitForTag(tag)
        composeRule.onNodeWithTag(tag)
            .performSemanticsAction(SemanticsActions.OnClick) { action ->
                assertTrue("$tag should invoke its click action", action())
            }
        composeRule.waitForIdle()
    }

    private fun clickContentDescriptionAction(description: String) {
        waitForContentDescription(description)
        composeRule.onNodeWithContentDescription(description)
            .performSemanticsAction(SemanticsActions.OnClick) { action ->
                assertTrue("$description should invoke its click action", action())
            }
        composeRule.waitForIdle()
    }

    private fun waitForTag(tag: String) {
        composeRule.waitUntil(5_000L) {
            runCatching { composeRule.onNodeWithTag(tag).assertIsDisplayed() }.isSuccess
        }
    }

    private fun waitForContentDescription(description: String) {
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()
        }
        // The settings body scrolls, and on a short window an option can sit below the fold.
        composeRule.onNodeWithContentDescription(description)
            .performScrollTo()
            .assertIsDisplayed()
    }

    private fun scrollCompactSettingsToDisplay() {
        val verticalScroll = composeRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
            useUnmergedTree = true,
        )
        val blueDescription = composeRule.activity.getString(R.string.settings_color_blue)
        for (step in 0 until 8) {
            try {
                composeRule.onNodeWithContentDescription(blueDescription).assertIsDisplayed()
                return
            } catch (_: AssertionError) {
                val viewport = verticalScroll.getUnclippedBoundsInRoot()
                val blueNodes = composeRule
                    .onAllNodesWithContentDescription(blueDescription)
                    .fetchSemanticsNodes()
                val distanceDp = if (blueNodes.isNotEmpty()) {
                    val target = composeRule.onNodeWithContentDescription(blueDescription)
                        .getUnclippedBoundsInRoot()
                    when {
                        target.bottom > viewport.bottom -> (target.bottom - viewport.bottom).value
                        target.top < viewport.top -> (target.top - viewport.top).value
                        else -> 0f
                    }
                } else {
                    0f
                }
                val distancePx = if (distanceDp == 0f) {
                    with(composeRule.density) {
                        (viewport.bottom - viewport.top).toPx() * 0.8f
                    }
                } else {
                    with(composeRule.density) { distanceDp.dp.toPx() }
                }
                verticalScroll.performSemanticsAction(SemanticsActions.ScrollBy) { action ->
                    action(0f, distancePx)
                }
                composeRule.waitForIdle()
            }
        }

        composeRule.onNodeWithContentDescription(blueDescription).performScrollTo()
    }
}
