package com.lavacrafter.notes.canvas.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CanvasSelectionActionMenuComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun actionMenuAtBottomRightRemainsInsideViewport() {
        composeRule.setContent {
            Box(
                modifier = Modifier
                    .size(width = 320.dp, height = 200.dp)
                    .testTag("selection-menu-viewport"),
            ) {
                ConstrainedSelectionActionMenu(
                    anchor = Offset(10_000f, 10_000f),
                    onCutSelection = {},
                    onCopySelection = {},
                    onDeleteSelection = {},
                )
            }
        }
        composeRule.waitForIdle()

        val viewport = composeRule.onNodeWithTag("selection-menu-viewport")
            .fetchSemanticsNode().boundsInRoot
        listOf("剪切", "复制", "删除").forEach { label ->
            composeRule.onNodeWithText(label).assertIsEnabled()
            val item = composeRule.onNodeWithText(label).fetchSemanticsNode().boundsInRoot
            assertTrue("$label exceeds right edge: $item vs $viewport", item.right <= viewport.right)
            assertTrue("$label exceeds bottom edge: $item vs $viewport", item.bottom <= viewport.bottom)
            assertTrue("$label exceeds left edge: $item vs $viewport", item.left >= viewport.left)
            assertTrue("$label exceeds top edge: $item vs $viewport", item.top >= viewport.top)
        }
    }
}
