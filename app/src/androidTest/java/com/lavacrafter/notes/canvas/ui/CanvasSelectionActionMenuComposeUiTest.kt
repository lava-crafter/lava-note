package com.lavacrafter.notes.canvas.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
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
        val rotationHandleY = 500f
        composeRule.setContent {
            Box(
                Modifier
                    .size(width = 320.dp, height = 240.dp)
                    .testTag("selection-menu-viewport"),
            ) {
                ConstrainedSelectionActionMenu(
                    anchor = SelectionMenuAnchor(120f, rotationHandleY, 200f, rotationHandleY),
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
        val menuAction = composeRule.onNodeWithText(composeRule.activity.getString(R.string.canvas_copy))
            .fetchSemanticsNode().boundsInRoot
        assertTrue(
            "selection menu must not cover rotation handle: $menuAction",
            menuAction.bottom < viewport.top + rotationHandleY,
        )
    }

    @Test
    fun selectionMenuMovesBelowRotatedChromeNearViewportTop() {
        val chrome = SelectionMenuAnchor(left = 80f, top = 12f, right = 240f, bottom = 180f)
        composeRule.setContent {
            Box(
                Modifier
                    .size(width = 320.dp, height = 240.dp)
                    .testTag("selection-menu-viewport"),
            ) {
                ConstrainedSelectionActionMenu(
                    anchor = chrome,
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
        assertTrue("selection menu overlaps rotated chrome: $menu", menu.top > viewport.top + chrome.bottom)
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
        // Anchor coordinates are physical pixels; keep enough room above it on xxhdpi devices.
        val anchorY = 500f
        composeRule.setContent {
            Box(
                Modifier
                    .size(width = 320.dp, height = 200.dp)
                    .testTag("paste-menu-viewport"),
            ) {
                CanvasPasteContextMenu(
                    state = pasteMenuState(
                        anchor = Offset(160f, anchorY),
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
        assertTrue("menu must be above anchor: $bounds", bounds.bottom < viewport.top + anchorY)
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
