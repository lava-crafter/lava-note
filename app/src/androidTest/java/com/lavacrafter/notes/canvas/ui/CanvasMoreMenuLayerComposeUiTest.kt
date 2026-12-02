// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.automation.AutomationTags
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CanvasMoreMenuLayerComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun rootContentsAndCallbacksUseTheSharedActionModel() {
        var imageCalls = 0
        var pdfImportCalls = 0

        setMenuContent(
            onImportImage = { imageCalls++ },
            onOpenPdfImport = { pdfImportCalls++ },
        )
        openRootMenu()

        composeRule.onNodeWithTag("lava-menu-item:add").assertIsDisplayed()
        composeRule.onNodeWithTag("lava-menu-item:export-pdf").assertIsDisplayed()
        composeRule.onAllNodesWithText("Add page").assertCountEquals(0)
        composeRule.onAllNodesWithText("Image").assertCountEquals(0)
        composeRule.onAllNodesWithText("PDF").assertCountEquals(0)

        composeRule.onNodeWithTag("lava-menu-item:add").performClick()
        composeRule.onNodeWithTag("lava-menu-item:image").assertIsDisplayed().performClick()
        assertEquals(1, imageCalls)

        openRootMenu()
        composeRule.onNodeWithTag("lava-menu-item:add").performClick()
        composeRule.onNodeWithTag("lava-menu-item:pdf").assertIsDisplayed().performClick()
        assertEquals(1, pdfImportCalls)

    }

    @Test
    fun exportPdfInvokesCallback() {
        var calls = 0
        setMenuContent(onOpenPdfExport = { calls++ })
        openRootMenu()

        composeRule.onNodeWithTag("lava-menu-item:export-pdf").performClick()

        assertEquals(1, calls)
    }

    @Test
    fun readingModeInvokesCallback() {
        var calls = 0
        setMenuContent(onEnterReading = { calls++ })
        openRootMenu()

        composeRule.onNodeWithTag("lava-menu-item:reading-mode").performClick()

        assertEquals(1, calls)
    }

    @Test
    fun mathWorkspaceInvokesCallback() {
        var calls = 0
        setMenuContent(onNavigateToMathPage = { calls++ })
        openRootMenu()

        composeRule.onNodeWithTag("lava-menu-item:math-workspace").performClick()

        assertEquals(1, calls)
    }

    @Test
    fun busyImageDisablesImageChildWithoutChangingPdfAvailability() {
        setMenuContent(imageImportInFlight = true)
        openRootMenu()

        composeRule.onNodeWithTag("lava-menu-item:add").performClick()
        composeRule.onNodeWithTag("lava-menu-item:image").assertIsNotEnabled()
        composeRule.onNodeWithTag("lava-menu-item:pdf").assertIsEnabled()
    }

    private fun openRootMenu() {
        composeRule.onNodeWithTag(AutomationTags.canvasActionMore).performClick()
        composeRule.waitForIdle()
    }

    private fun setMenuContent(
        imageImportInFlight: Boolean = false,
        pdfImportInFlight: Boolean = false,
        pdfExportInFlight: Boolean = false,
        onImportImage: () -> Unit = {},
        onOpenPdfImport: () -> Unit = {},
        onOpenPdfExport: () -> Unit = {},
        onEnterReading: () -> Unit = {},
        onNavigateToMathPage: () -> Unit = {},
    ) {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    CanvasMoreMenuLayer(
                        interactionKey = Unit,
                        pdfImportInFlight = pdfImportInFlight,
                        onOpenPdfImport = onOpenPdfImport,
                        imageImportInFlight = imageImportInFlight,
                        onImportImage = onImportImage,
                        pdfExportInFlight = pdfExportInFlight,
                        onOpenPdfExport = onOpenPdfExport,
                        onEnterReading = onEnterReading,
                        onNavigateToMathPage = onNavigateToMathPage,
                    )
                }
            }
        }
    }
}
