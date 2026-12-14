// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.R
import com.lavacrafter.notes.captureUiPhase1Screenshot
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.ColorFamily
import com.lavacrafter.notes.data.ThemeMode
import com.lavacrafter.notes.references.TargetPresentations
import com.lavacrafter.notes.tasks.domain.TaskDefaults
import com.lavacrafter.notes.tasks.domain.TaskTime
import com.lavacrafter.notes.tasks.editor.TaskEditValues
import com.lavacrafter.notes.tasks.editor.TaskEditorSession
import com.lavacrafter.notes.tasks.editor.TaskEditorUiState
import com.lavacrafter.notes.tasks.editor.ui.TaskEditorScreen
import com.lavacrafter.notes.tasks.ui.TasksScreen
import com.lavacrafter.notes.tasks.ui.TaskManagementDialog
import com.lavacrafter.notes.tasks.ui.TaskBatchDialog
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import com.lavacrafter.notes.ui.design.lavaColorScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TaskChromeThemeComposeUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun boardBackgroundUsesAppThemeForEverySystemAndAppMode() = checkBackground(editor = false)

    @Test fun editorBackgroundUsesAppThemeForEverySystemAndAppMode() = checkBackground(editor = true)

    @Test fun managementDialogUsesAppThemeForEverySystemAndAppMode() = checkDialog(management = true)

    @Test fun batchDialogUsesAppThemeForEverySystemAndAppMode() = checkDialog(management = false)

    @Test fun editorActionsRemainReachableWithLargeFontAndReducedHeight() {
        val detail = TaskEditorUiState(session = TaskEditorSession("large-font", creationId = "creation",
            value = TaskEditValues(title = "Large font task", materialsEnabled = true)), snapshot = TaskDefaults.snapshot(), loading = false)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.8f)) {
                LavaNoteTheme(SettingsUiState(themeMode = ThemeMode.DARK)) {
                    Box(Modifier.requiredSize(360.dp, 320.dp)) {
                        TaskEditorScreen(detail, emptyList(), emptyList(), TargetPresentations(emptyList()), TaskTime(),
                            onEdit = {}, onRequestLeave = {}, onReloadLatest = {}, onDismissError = {}, onAddTarget = { _, _, _ -> },
                            onRemoveLink = {}, onCreateLinkedNote = { _, _, _ -> })
                    }
                }
            }
        }
        compose.onNodeWithTag("task-editor-save-status").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("task-editor-time").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("task-editor-create-material").performScrollTo().assertIsDisplayed()
        captureUiPhase1Screenshot("editor-large-font")
    }

    @Test fun followingTheSystemSwitchesWithTheSystemNightMode() {
        val systemDarkState = mutableStateOf(false)
        var surface = Color.Unspecified
        compose.setContent {
            val config = Configuration(LocalConfiguration.current).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    if (systemDarkState.value) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            }
            CompositionLocalProvider(LocalConfiguration provides config) {
                LavaNoteTheme(SettingsUiState(themeMode = ThemeMode.SYSTEM, colorFamily = ColorFamily.ORANGE)) {
                    val appSurface = MaterialTheme.colorScheme.surface
                    SideEffect { surface = appSurface }
                }
            }
        }
        for (systemDark in listOf(false, true, false)) {
            compose.runOnIdle { systemDarkState.value = systemDark }
            compose.runOnIdle {
                assertEquals("systemDark=$systemDark", lavaColorScheme(systemDark, ColorFamily.ORANGE).surface, surface)
            }
        }
    }

    private fun checkBackground(editor: Boolean) {
        val modes = mutableStateOf(false to true)
        var surface = Color.Unspecified
        var onSurface = Color.Unspecified
        val snapshot = TaskDefaults.snapshot()
        val browser = TaskBrowserState(snapshot = snapshot,
            session = TaskBrowserSession(boardId = snapshot.roles.globalBoardId), loading = false)
        val detail = TaskEditorUiState(session = TaskEditorSession("theme", creationId = "creation",
            value = TaskEditValues(title = "Theme task")), snapshot = snapshot, loading = false)
        compose.setContent {
            val (appDark, systemDark) = modes.value
            val config = Configuration(LocalConfiguration.current).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    if (systemDark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            }
            CompositionLocalProvider(LocalConfiguration provides config) {
                Box(Modifier.fillMaxSize().background(if (systemDark) Color.Black else Color.White)) {
                    LavaNoteTheme(SettingsUiState(themeMode = if (appDark) ThemeMode.DARK else ThemeMode.LIGHT)) {
                        val appSurface = MaterialTheme.colorScheme.surface
                        val appOnSurface = MaterialTheme.colorScheme.onSurface
                        SideEffect { surface = appSurface; onSurface = appOnSurface }
                        if (editor) {
                            TaskEditorScreen(detail, emptyList(), emptyList(), TargetPresentations(emptyList()), TaskTime(),
                                onEdit = {}, onRequestLeave = {}, onReloadLatest = {}, onDismissError = {}, onAddTarget = { _, _, _ -> },
                                onRemoveLink = {}, onCreateLinkedNote = { _, _, _ -> })
                        } else {
                            TasksScreen(
                                browser,
                                LavaWindowClass(LavaWindowWidthClass.EXPANDED),
                                {},
                                {},
                                {},
                                {},
                                {},
                                {},
                                { _, _ -> },
                                {},
                                {},
                                {},
                                {},
                                {}
                            )
                        }
                    }
                }
            }
        }
        for (appDark in listOf(false, true)) for (systemDark in listOf(true, false)) {
            compose.runOnIdle { modes.value = appDark to systemDark }
            val pixels = compose.onRoot().captureToImage().toPixelMap()
            assertEquals("editor=$editor appDark=$appDark systemDark=$systemDark",
                surface.toArgb(), pixels[2, 2].toArgb())
            if (editor) {
                val heading = compose.onNodeWithText(compose.activity.getString(R.string.task_editor_title))
                    .captureToImage().toPixelMap()
                val themedInk = (0 until heading.height).any { y ->
                    (0 until heading.width).any { x -> heading[x, y].toArgb() == onSurface.toArgb() }
                }
                assertTrue("Editor heading must use app onSurface: appDark=$appDark systemDark=$systemDark", themedInk)
            }
            if (systemDark != appDark) captureUiPhase1Screenshot("${if (editor) "editor" else "board"}-${if (appDark) "dark" else "light"}")
        }
    }

    private fun checkDialog(management: Boolean) {
        val modes = mutableStateOf(false to true)
        var surface = Color.Unspecified
        val snapshot = TaskDefaults.snapshot()
        val browser = TaskBrowserState(snapshot = snapshot,
            session = TaskBrowserSession(boardId = snapshot.roles.globalBoardId), loading = false)
        compose.setContent {
            val (appDark, systemDark) = modes.value
            val config = Configuration(LocalConfiguration.current).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    if (systemDark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            }
            CompositionLocalProvider(LocalConfiguration provides config) {
                LavaNoteTheme(SettingsUiState(themeMode = if (appDark) ThemeMode.DARK else ThemeMode.LIGHT)) {
                    val appSurface = if (management) MaterialTheme.colorScheme.surface else AlertDialogDefaults.containerColor
                    SideEffect { surface = appSurface }
                    if (management) TaskManagementDialog(browser, {}, {})
                    else TaskBatchDialog(browser, setOf("task"), {}, {})
                }
            }
        }
        for (appDark in listOf(false, true)) for (systemDark in listOf(true, false)) {
            compose.runOnIdle { modes.value = appDark to systemDark }
            val pixels = compose.onNode(isDialog()).captureToImage().toPixelMap()
            assertEquals("management=$management appDark=$appDark systemDark=$systemDark",
                surface.toArgb(), pixels[pixels.width / 2, 10].toArgb())
            if (systemDark != appDark) captureUiPhase1Screenshot("${if (management) "management" else "batch"}-${if (appDark) "dark" else "light"}")
        }
    }
}
