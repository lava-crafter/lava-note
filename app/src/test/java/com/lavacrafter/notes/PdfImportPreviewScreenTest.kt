// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.net.Uri
import android.os.Looper
import android.view.View
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.lavacrafter.notes.app.PdfImportPageChoice
import com.lavacrafter.notes.app.PdfImportPreviewUiState
import com.lavacrafter.notes.app.PdfImportPreviewViewModel
import com.lavacrafter.notes.data.PdfImportPreview
import com.lavacrafter.notes.data.PdfSourcePageSize
import com.lavacrafter.notes.data.StagedAsset
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfImportPreviewScreenTest {
    @get:Rule val composeRule = createComposeRule()

    private val root: File = Files.createTempDirectory("pdf-import-preview-screen").toFile()
    private var taken: PdfImportPageChoice? = null
    private var cancelled = false

    @After
    fun tearDown() {
        taken?.preview?.close()
        root.deleteRecursively()
    }

    /** Wide, short pages, so all three fit on screen without scrolling. */
    private fun preview(): PdfImportPreview {
        val file = File(root, "copy.tmp").apply { writeText("not rendered under Robolectric") }
        return PdfImportPreview(
            StagedAsset(file, "sha"),
            List(3) { PdfSourcePageSize(800f, 200f) },
            Uri.parse("content://documents/notes.pdf"),
            "notes.pdf",
        )
    }

    private fun showScreen(): PdfImportPreviewViewModel {
        val viewModel = PdfImportPreviewViewModel { preview() }
        viewModel.open(listOf(Uri.parse("content://documents/notes.pdf")))
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.setContent {
            val state by viewModel.state.collectAsState()
            if (state != PdfImportPreviewUiState.Idle) {
                PdfImportPreviewScreen(
                    state = state,
                    importing = false,
                    onTogglePage = viewModel::toggle,
                    onSelectAll = viewModel::selectAll,
                    onSelectNone = viewModel::selectNone,
                    onImport = { taken = viewModel.take() },
                    onSkip = viewModel::skip,
                    onCancel = { cancelled = true; viewModel.cancelAll() },
                )
            }
        }
        return viewModel
    }

    @Test
    fun everyPageIsCheckedAtFirst() {
        showScreen()

        (0 until 3).forEach { composeRule.onNodeWithTag(pdfImportPreviewPageTag(it)).assertIsOn() }
        composeRule.onNodeWithText("3 of 3 pages selected").assertExists()
        composeRule.onNodeWithTag(PDF_IMPORT_PREVIEW_TOGGLE_ALL_TAG).assertTextEquals("Select none")
        composeRule.onNodeWithTag(PDF_IMPORT_PREVIEW_IMPORT_TAG).assertIsEnabled().assertTextEquals("Import (3)")
    }

    @Test
    fun theScreenStaysClearOfTheSystemBars() {
        lateinit var view: View
        composeRule.setContent {
            view = LocalView.current
            PdfImportPreviewScreen(PdfImportPreviewUiState.Loading(1, 1), false, {}, {}, {}, {}, {}, {})
        }
        val before = composeRule.onNodeWithTag(PDF_IMPORT_PREVIEW_IMPORT_TAG).getBoundsInRoot()
        composeRule.runOnUiThread {
            ViewCompat.dispatchApplyWindowInsets(
                view.rootView,
                WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 40, 0, 0))
                    .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 30, 0))
                    .build(),
            )
        }
        composeRule.waitForIdle()

        val after = composeRule.onNodeWithTag(PDF_IMPORT_PREVIEW_IMPORT_TAG).getBoundsInRoot()
        with(composeRule.density) {
            assertEquals(before.top + 40.toDp(), after.top)
            assertEquals(before.right - 30.toDp(), after.right)
        }
    }

    @Test
    fun selectNoneThenPickingPagesImportsOnlyThose() {
        showScreen()

        composeRule.onNodeWithTag(PDF_IMPORT_PREVIEW_TOGGLE_ALL_TAG).performClick()
        (0 until 3).forEach { composeRule.onNodeWithTag(pdfImportPreviewPageTag(it)).assertIsOff() }
        composeRule.onNodeWithTag(PDF_IMPORT_PREVIEW_IMPORT_TAG).assertIsNotEnabled()
        composeRule.onNodeWithTag(PDF_IMPORT_PREVIEW_TOGGLE_ALL_TAG).assertTextEquals("Select all")

        composeRule.onNodeWithTag(pdfImportPreviewPageTag(2)).performClick()
        composeRule.onNodeWithTag(pdfImportPreviewPageTag(0)).performClick()
        composeRule.onNodeWithTag(pdfImportPreviewPageTag(0)).assertIsOn()
        composeRule.onNodeWithTag(pdfImportPreviewPageTag(1)).assertIsOff()
        composeRule.onNodeWithTag(PDF_IMPORT_PREVIEW_IMPORT_TAG).assertIsEnabled().performClick()

        assertEquals(listOf(0, 2), taken?.sourcePageIndexes)
        composeRule.onNodeWithTag(PDF_IMPORT_PREVIEW_IMPORT_TAG).assertDoesNotExist()
    }

    @Test
    fun backCancelsTheImport() {
        showScreen()

        composeRule.onNode(androidx.compose.ui.test.hasContentDescription("Cancel import")).performClick()

        assertEquals(true, cancelled)
        assertNull(taken)
        composeRule.onNodeWithTag(PDF_IMPORT_PREVIEW_IMPORT_TAG).assertDoesNotExist()
    }
}
