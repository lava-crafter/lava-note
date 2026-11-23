package com.lavacrafter.notes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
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

    private val pages = (0 until 3).map { index ->
        PageContentData(pageId = index + 1L, pageIndex = index, pageSize = PageSizeData(width = 200f, height = 280f))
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

    private fun awaitPreview(page: Int) {
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithContentDescription("Page $page preview").fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** Portrait and narrow panes (<840dp) put the form inside a LazyColumn; a nested verticalScroll throws on measure. */
    @Test
    @Config(sdk = [35], qualifiers = "en-w600dp-h1000dp")
    fun compactLayoutOpensWithPreviews() {
        setScreen()
        composeRule.onNodeWithText("Pages").assertExists()
        awaitPreview(1)
        composeRule.onRoot().captureToImage()
    }

    /** A preview whose inputs change replaces its bitmap; the replaced one must not be recycled while still drawn. */
    @Test
    @Config(sdk = [35], qualifiers = "en-w1280dp-h800dp")
    fun wideLayoutSurvivesPreviewReplacementAndRedraw() {
        setScreen()
        awaitPreview(1)
        composeRule.onRoot().captureToImage()
        repeat(3) {
            composeRule.onNodeWithText("Grayscale").performClick()
            composeRule.onRoot().captureToImage()
            awaitPreview(1)
            composeRule.onRoot().captureToImage()
            composeRule.onAllNodesWithText("Color").onLast().performClick()
            composeRule.onRoot().captureToImage()
            awaitPreview(1)
            composeRule.onRoot().captureToImage()
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-w1280dp-h800dp")
    fun leavingTheScreenAfterPreviewsDoesNotCrash() {
        var visible by mutableStateOf(true)
        setScreen { visible }
        awaitPreview(1)
        composeRule.onRoot().captureToImage()
        visible = false
        composeRule.waitForIdle()
    }
}
