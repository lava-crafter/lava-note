// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.automation.AutomationTags
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w800dp-h1200dp")
class CanvasMoreMenuLayerRobolectricTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun rootAndAddSubmenuExposeOnlyTheSpecifiedActions() {
        val imageCalls = mutableStateOf(0)
        val pdfImportCalls = mutableStateOf(0)

        setMenuContent(
            onImportImage = { imageCalls.value++ },
            onOpenPdfImport = { pdfImportCalls.value++ },
        )
        openRootMenu()

        composeRule.onNodeWithTag("lava-menu-item:add").assertIsDisplayed()
        composeRule.onNodeWithTag("lava-menu-item:export-pdf").assertIsDisplayed()
        composeRule.onAllNodesWithText("Add page").assertCountEquals(0)
        composeRule.onAllNodesWithText("Image").assertCountEquals(0)
        composeRule.onAllNodesWithText("PDF").assertCountEquals(0)

        composeRule.onNodeWithTag("lava-menu-item:add").performClick()
        composeRule.onNodeWithTag("lava-menu-item:image").assertIsDisplayed()
        composeRule.onNodeWithTag("lava-menu-item:pdf").assertIsDisplayed()
        composeRule.onNodeWithTag("lava-menu-item:image").performClick()
        composeRule.runOnIdle {
            assertEquals(1, imageCalls.value)
            assertEquals(0, pdfImportCalls.value)
        }

        openRootMenu()
        composeRule.onNodeWithTag("lava-menu-item:add").performClick()
        composeRule.onNodeWithTag("lava-menu-item:pdf").performClick()

        composeRule.runOnIdle {
            assertEquals(1, pdfImportCalls.value)
        }
    }

    @Test
    fun busyImageDisablesOnlyTheImageChild() {
        setMenuContent(imageImportInFlight = true)
        openRootMenu()

        composeRule.onNodeWithTag("lava-menu-item:add").performClick()
        composeRule.onNodeWithTag("lava-menu-item:image").assertIsNotEnabled()
        composeRule.onNodeWithTag("lava-menu-item:pdf").assertIsEnabled()
    }

    private fun openRootMenu() {
        composeRule.onNodeWithTag(AutomationTags.canvasActionMore).performClick()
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
