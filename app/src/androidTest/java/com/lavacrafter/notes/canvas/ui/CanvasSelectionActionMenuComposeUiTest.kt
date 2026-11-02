package com.lavacrafter.notes.canvas.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SelectionMenuAnchor
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import android.net.Uri
import com.lavacrafter.notes.canvas.clipboard.CanvasPasteMenuState
import com.lavacrafter.notes.canvas.clipboard.PasteCandidate

class CanvasSelectionActionMenuComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @org.junit.Before fun prepareRequestedOrientation() {
        com.lavacrafter.notes.prepareUiPhase2Orientation()
        composeRule.waitForIdle()
        com.lavacrafter.notes.assertUiPhase2Orientation()
    }

    @org.junit.After fun verifyRequestedOrientation() {
        com.lavacrafter.notes.assertUiPhase2Orientation()
    }

    @Test fun cropAndDeleteStayAdjacentInsideNarrowLargeFontViewport() {
        composeRule.setContent {
            val density = LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                LocalDensity provides androidx.compose.ui.unit.Density(density.density, 1.8f),
            ) {
                Box(Modifier.size(320.dp, 300.dp).testTag("crop-menu-viewport")) {
                    ConstrainedSelectionActionMenu(
                        anchor = SelectionMenuAnchor(300f, 300f, 400f, 400f),
                        onCutSelection = {}, onCopySelection = {}, onPasteSelection = {},
                        pasteEnabled = true, onDeleteSelection = {}, onCropImage = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        val viewport = composeRule.onNodeWithTag("crop-menu-viewport").fetchSemanticsNode().boundsInRoot
        val crop = composeRule.onNodeWithTag("image-crop").fetchSemanticsNode().boundsInRoot
        val delete = composeRule.onNodeWithText(composeRule.activity.getString(R.string.canvas_delete)).fetchSemanticsNode().boundsInRoot
        assertTrue(crop.right <= delete.left)
        assertTrue(kotlin.math.abs(crop.center.y - delete.center.y) < 2f)
        assertTrue(crop.left >= viewport.left && delete.right <= viewport.right)
        assertTrue(crop.top >= viewport.top && delete.bottom <= viewport.bottom)
    }

    @Test fun cropModeShowsOnlyCompletionAndCancellationActions() {
        var completed = false
        var cancelled = false
        composeRule.setContent {
            Box(Modifier.size(320.dp, 240.dp)) {
                ConstrainedSelectionActionMenu(
                    anchor = SelectionMenuAnchor(100f, 150f, 200f, 200f),
                    onCutSelection = {}, onCopySelection = {}, onPasteSelection = {}, pasteEnabled = true,
                    onDeleteSelection = {}, imageCropActive = true,
                    onCompleteImageCrop = { completed = true }, onCancelImageCrop = { cancelled = true },
                )
            }
        }
        composeRule.onNodeWithTag("image-crop-done").performClick()
        composeRule.onNodeWithTag("image-crop-cancel").performClick()
        composeRule.runOnIdle { assertTrue(completed && cancelled) }
        assertTrue(composeRule.onAllNodesWithText(composeRule.activity.getString(R.string.canvas_delete)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun actionMenuAtBottomRightRemainsInsideViewport() {
        var pasteClicks = 0
        composeRule.setContent {
            Box(
                modifier = Modifier
                    .size(width = 320.dp, height = 200.dp)
                    .testTag("selection-menu-viewport"),
            ) {
                ConstrainedSelectionActionMenu(
                    anchor = SelectionMenuAnchor(10_000f, 10_000f, 10_000f, 10_000f),
                    onCutSelection = {},
                    onCopySelection = {},
                    onPasteSelection = { pasteClicks += 1 },
                    pasteEnabled = true,
                    onDeleteSelection = {},
                )
            }
        }
        composeRule.waitForIdle()

        val viewport = composeRule.onNodeWithTag("selection-menu-viewport")
            .fetchSemanticsNode().boundsInRoot
        listOf(
            R.string.canvas_cut,
            R.string.canvas_copy,
            R.string.canvas_paste,
            R.string.canvas_delete,
        ).map(composeRule.activity::getString).forEach { label ->
            composeRule.onNodeWithText(label).assertIsEnabled()
            val item = composeRule.onNodeWithText(label).fetchSemanticsNode().boundsInRoot
            assertTrue("$label exceeds right edge: $item vs $viewport", item.right <= viewport.right)
            assertTrue("$label exceeds bottom edge: $item vs $viewport", item.bottom <= viewport.bottom)
            assertTrue("$label exceeds left edge: $item vs $viewport", item.left >= viewport.left)
            assertTrue("$label exceeds top edge: $item vs $viewport", item.top >= viewport.top)
        }
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.canvas_paste)).performClick()
        composeRule.runOnIdle { assertTrue(pasteClicks == 1) }
    }

    @Test
    fun selectionMenuDisablesPasteWithoutCandidate() {
        composeRule.setContent {
            Box(Modifier.size(width = 320.dp, height = 200.dp)) {
                ConstrainedSelectionActionMenu(
                    anchor = SelectionMenuAnchor(0f, 0f, 0f, 0f),
                    onCutSelection = {},
                    onCopySelection = {},
                    onPasteSelection = {},
                    pasteEnabled = false,
                    onDeleteSelection = {},
                )
            }
        }

        composeRule.onNodeWithText(composeRule.activity.getString(R.string.canvas_paste)).assertIsNotEnabled()
    }

    @Test
    fun selectionMenuStaysAboveRotationHandleAnchor() {
        composeRule.setContent {
            BoxWithConstraints(
                Modifier
                    .size(width = 320.dp, height = 240.dp)
                    .testTag("selection-menu-viewport"),
            ) {
                val density = LocalDensity.current
                val viewportWidthPx = with(density) { maxWidth.toPx() }
                val viewportHeightPx = with(density) { maxHeight.toPx() }
                val rotationHandleY = viewportHeightPx * 0.75f
                ConstrainedSelectionActionMenu(
                    anchor = SelectionMenuAnchor(
                        left = viewportWidthPx * 0.375f,
                        top = rotationHandleY,
                        right = viewportWidthPx * 0.625f,
                        bottom = rotationHandleY,
                    ),
                    onCutSelection = {},
                    onCopySelection = {},
                    onPasteSelection = {},
                    pasteEnabled = true,
                    onDeleteSelection = {},
                )
            }
        }
        composeRule.waitForIdle()

        val viewport = composeRule.onNodeWithTag("selection-menu-viewport").fetchSemanticsNode().boundsInRoot
        val rotationHandleY = viewport.top + viewport.height * 0.75f
        val menu = composeRule.onNodeWithTag("selection-action-menu")
            .fetchSemanticsNode().boundsInRoot
        val anchor = SelectionMenuAnchor(
            left = viewport.left + viewport.width * 0.375f,
            top = rotationHandleY,
            right = viewport.left + viewport.width * 0.625f,
            bottom = rotationHandleY,
        )
        assertTrue(
            "rotation handle anchor must be inside viewport: $anchor vs $viewport",
            anchor.left >= viewport.left &&
                anchor.top >= viewport.top &&
                anchor.right <= viewport.right &&
                anchor.bottom <= viewport.bottom,
        )
        assertTrue(
            "selection menu must not cover rotation handle: $menu",
            menu.bottom < rotationHandleY,
        )
    }

    @Test
    fun selectionMenuMovesBelowRotatedChromeNearViewportTop() {
        composeRule.setContent {
            BoxWithConstraints(
                Modifier
                    .size(width = 320.dp, height = 240.dp)
                    .testTag("selection-menu-viewport"),
            ) {
                val density = LocalDensity.current
                val viewportWidthPx = with(density) { maxWidth.toPx() }
                val viewportHeightPx = with(density) { maxHeight.toPx() }
                ConstrainedSelectionActionMenu(
                    anchor = SelectionMenuAnchor(
                        left = viewportWidthPx * 0.25f,
                        top = viewportHeightPx * 0.05f,
                        right = viewportWidthPx * 0.75f,
                        bottom = viewportHeightPx * 0.35f,
                    ),
                    onCutSelection = {},
                    onCopySelection = {},
                    onPasteSelection = {},
                    pasteEnabled = true,
                    onDeleteSelection = {},
                )
            }
        }
        composeRule.waitForIdle()

        val viewport = composeRule.onNodeWithTag("selection-menu-viewport").fetchSemanticsNode().boundsInRoot
        val menu = composeRule.onNodeWithTag("selection-action-menu").fetchSemanticsNode().boundsInRoot
        val chrome = SelectionMenuAnchor(
            left = viewport.left + viewport.width * 0.25f,
            top = viewport.top + viewport.height * 0.05f,
            right = viewport.left + viewport.width * 0.75f,
            bottom = viewport.top + viewport.height * 0.35f,
        )
        assertTrue(
            "rotated chrome must be inside viewport: $chrome vs $viewport",
            chrome.left >= viewport.left &&
                chrome.top >= viewport.top &&
                chrome.right <= viewport.right &&
                chrome.bottom <= viewport.bottom,
        )
        assertTrue("selection menu overlaps rotated chrome: $menu", menu.top > chrome.bottom)
    }

    @Test
    fun pasteMenuShowsDisabledActionWithoutCandidate() {
        composeRule.setContent {
            Box(Modifier.size(width = 320.dp, height = 200.dp)) {
                CanvasPasteContextMenu(
                    state = pasteMenuState(candidate = null),
                    onPaste = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithText(composeRule.activity.getString(R.string.canvas_paste)).assertIsNotEnabled()
    }

    @Test
    fun pasteMenuIsAboveAnchorAndEnabledForSystemImage() {
        composeRule.setContent {
            BoxWithConstraints(
                Modifier
                    .size(width = 320.dp, height = 200.dp)
                    .testTag("paste-menu-viewport"),
            ) {
                val density = LocalDensity.current
                val viewportWidthPx = with(density) { maxWidth.toPx() }
                val viewportHeightPx = with(density) { maxHeight.toPx() }
                val anchor = Offset(
                    x = viewportWidthPx * 0.5f,
                    y = viewportHeightPx * 0.72f,
                )
                CanvasPasteContextMenu(
                    state = pasteMenuState(
                        anchor = anchor,
                        candidate = PasteCandidate.SystemImage(Uri.parse("content://test/image"), 1L),
                    ),
                    onPaste = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(composeRule.activity.getString(R.string.canvas_paste)).assertIsEnabled()
        val bounds = composeRule.onNodeWithText(composeRule.activity.getString(R.string.canvas_paste))
            .fetchSemanticsNode().boundsInRoot
        val viewport = composeRule.onNodeWithTag("paste-menu-viewport").fetchSemanticsNode().boundsInRoot
        val anchor = Offset(
            x = viewport.left + viewport.width * 0.5f,
            y = viewport.top + viewport.height * 0.72f,
        )
        assertTrue("anchor must be inside viewport: $anchor vs $viewport", anchor.x in viewport.left..viewport.right && anchor.y in viewport.top..viewport.bottom)
        assertTrue("menu must be above anchor: $bounds", bounds.bottom < anchor.y)
    }

    private fun pasteMenuState(
        anchor: Offset = Offset(160f, 120f),
        candidate: PasteCandidate.SystemImage?,
    ) = CanvasPasteMenuState(
        anchorScreen = anchor,
        anchorDocument = Offset.Zero,
        pageIndex = 0,
        pageId = 1L,
        pageWidthPx = 100f,
        pageHeightPx = 100f,
        centerXOnPage = 50f,
        centerYOnPage = 50f,
        candidate = candidate,
    )
}
