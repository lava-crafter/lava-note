// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.SelectionMenuAnchor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w400dp-h800dp")
class ImageCropMenuTest {
    @get:Rule val composeRule = createComposeRule()

    @Test fun largeFontNarrowMenuKeepsCropImmediatelyLeftOfDeleteInsideViewport() {
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.8f)) {
                Box(Modifier.size(320.dp, 300.dp).testTag("viewport")) {
                    ConstrainedSelectionActionMenu(
                        SelectionMenuAnchor(400f, 400f, 500f, 500f), {}, {}, {}, true, {}, onCropImage = {},
                    )
                }
            }
        }
        val viewport = composeRule.onNodeWithTag("viewport").fetchSemanticsNode().boundsInRoot
        val crop = composeRule.onNodeWithTag("image-crop").fetchSemanticsNode().boundsInRoot
        val delete = composeRule.onNodeWithText("Delete").fetchSemanticsNode().boundsInRoot
        assertTrue(crop.right <= delete.left)
        assertEquals(crop.center.y, delete.center.y, 1f)
        assertTrue(crop.left >= viewport.left && delete.right <= viewport.right)
        assertTrue(crop.top >= viewport.top && delete.bottom <= viewport.bottom)
    }

    @Test fun nonImageSelectionHasNoCropEntry() {
        composeRule.setContent {
            Box(Modifier.size(320.dp, 300.dp)) {
                ConstrainedSelectionActionMenu(SelectionMenuAnchor(100f, 100f, 200f, 200f), {}, {}, {}, true, {})
            }
        }
        composeRule.onAllNodesWithText("Crop picture").assertCountEquals(0)
    }

    @Test fun cropModeReplacesNormalEditingActionsWithDoneAndCancel() {
        var completed = 0
        var cancelled = 0
        composeRule.setContent {
            Box(Modifier.size(320.dp, 300.dp)) {
                ConstrainedSelectionActionMenu(
                    SelectionMenuAnchor(100f, 100f, 200f, 200f), {}, {}, {}, true, {},
                    imageCropActive = true, onCompleteImageCrop = { completed++ }, onCancelImageCrop = { cancelled++ },
                )
            }
        }
        composeRule.onAllNodesWithText("Delete").assertCountEquals(0)
        composeRule.onAllNodesWithText("Copy").assertCountEquals(0)
        composeRule.onNodeWithTag("image-crop-done").performClick()
        composeRule.onNodeWithTag("image-crop-cancel").performClick()
        assertEquals(1, completed)
        assertEquals(1, cancelled)
    }
}
