// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.PageBackgroundData
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PdfExportScreenTest {
    @get:Rule val composeRule = createComposeRule()

    // The grid lines are slightly blue (0xFFD7DCE1), so about a quarter of a color preview's pixels have blue > red,
    // while a grayscale preview has almost none (a few rounding pixels). That tells the tests which bitmap is shown.
    private val pages = (0 until 3).map { index ->
        PageContentData(
            pageId = index + 1L,
            pageIndex = index,
            pageSize = PageSizeData(width = 200f, height = 280f),
            background = PageBackgroundData(kind = PageBackgroundKind.GRID, params = mapOf("spacingPx" to "8")),
        )
    }
    private val layout = PageLayout.build(
        pageContents = pages,
        defaultPageWidthPx = 200f,
        defaultPageHeightPx = 280f,
        pageGapPx = 0f,
    )

    private fun setScreen(visible: () -> Boolean = { true }) {
        composeRule.setContent {
            if (visible()) {
                PdfExportScreen(
                    noteId = 1L,
                    defaultFileName = "note",
                    drawingData = DrawingData(),
                    mathWidgets = emptyList(),
                    pageLayout = layout,
                    canvasConfig = CanvasConfig(),
                    pageContents = pages,
                    imageObjects = emptyList(),
                    noteContentFileStore = null,
                    mathRenderConfig = MathRenderConfig.Default,
                    exporting = false,
                    onDismiss = {},
                    onConfirm = { _, _ -> },
                )
            }
        }
    }

    private fun previewExists() =
        composeRule.onAllNodesWithContentDescription(PREVIEW).fetchSemanticsNodes().isNotEmpty()

    /** Draws page 1's preview and returns the share of blue-tinted pixels; drawing a recycled bitmap throws here. */
    private fun blueShareOfPreview(): Float {
        val pixels = composeRule.onNodeWithContentDescription(PREVIEW).captureToImage().toPixelMap()
        var count = 0
        for (y in 0 until pixels.height) {
            for (x in 0 until pixels.width) {
                val color = pixels[x, y]
                if ((color.blue - color.red) * 255f >= 4f) count++
            }
        }
        return count.toFloat() / (pixels.width * pixels.height)
    }

    /** Waits until page 1 shows a bitmap rendered in the given mode, not just any bitmap. */
    private fun awaitPreview(grayscale: Boolean) {
        composeRule.waitUntil(10_000) { previewExists() && (blueShareOfPreview() < GRAYSCALE_MAX_BLUE_SHARE) == grayscale }
    }

    /** Taps the option's label text, not its RadioButton, and checks that the row became selected. */
    private fun selectOption(label: String) {
        // "Color" is also the section heading; the option row comes after it.
        val option = composeRule.onAllNodesWithText(label).onLast()
        option.performScrollTo()
        option.performClick()
        option.assertIsSelected()
    }

    /** Portrait and narrow panes (<840dp) put the form inside a LazyColumn; a nested verticalScroll throws on measure. */
    @Test
    @Config(sdk = [35], qualifiers = "en-w600dp-h1000dp")
    fun compactLayoutOpensWithPreviews() {
        setScreen()
        composeRule.onNodeWithText("Pages").assertExists()
        awaitPreview(grayscale = false)
        composeRule.onRoot().captureToImage()
    }

    /** Switching color mode replaces each preview bitmap; the outgoing one is recycled, the incoming one drawn. */
    @Test
    @Config(sdk = [35], qualifiers = "en-w1280dp-h800dp")
    fun wideLayoutSurvivesPreviewReplacementAndRedraw() {
        setScreen()
        awaitPreview(grayscale = false)
        repeat(3) {
            selectOption("Grayscale")
            composeRule.onRoot().captureToImage()
            awaitPreview(grayscale = true)
            composeRule.onRoot().captureToImage()
            selectOption("Color")
            composeRule.onRoot().captureToImage()
            awaitPreview(grayscale = false)
            composeRule.onRoot().captureToImage()
        }
    }

    /** Leaving after a replacement disposes the current bitmap; the screen must go away cleanly. */
    @Test
    @Config(sdk = [35], qualifiers = "en-w1280dp-h800dp")
    fun leavingTheScreenAfterAReplacementDoesNotCrash() {
        var visible by mutableStateOf(true)
        setScreen { visible }
        awaitPreview(grayscale = false)
        selectOption("Grayscale")
        awaitPreview(grayscale = true)
        visible = false
        composeRule.waitForIdle()
        assertTrue(!previewExists())
    }

    private companion object {
        const val PREVIEW = "Page 1 preview"
        const val GRAYSCALE_MAX_BLUE_SHARE = 0.01f
    }
}
