// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.toolbar

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * At scroll position 0 the only hidden content is past the end of the toolbar, so only that end
 * fades. Content is red on a white background: a faded pixel turns towards white.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolbarScrollFadeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun leftToRightFadesOnlyTheRightEnd() {
        val image = render(ToolbarOrientation.HORIZONTAL, LayoutDirection.Ltr)

        assertEquals(RED, image.getPixel(0, image.height / 2))
        assertNotEquals(RED, image.getPixel(image.width - 1, image.height / 2))
    }

    @Test
    fun rightToLeftFadesOnlyTheLeftEnd() {
        val image = render(ToolbarOrientation.HORIZONTAL, LayoutDirection.Rtl)

        assertNotEquals(RED, image.getPixel(0, image.height / 2))
        assertEquals(RED, image.getPixel(image.width - 1, image.height / 2))
    }

    @Test
    fun verticalFadesOnlyTheBottomEndAlsoRightToLeft() {
        val image = render(ToolbarOrientation.VERTICAL, LayoutDirection.Rtl)

        assertEquals(RED, image.getPixel(image.width / 2, 0))
        assertNotEquals(RED, image.getPixel(image.width / 2, image.height - 1))
    }

    private fun render(orientation: ToolbarOrientation, direction: LayoutDirection): Bitmap {
        val tag = "fade-$orientation-$direction"
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                val scrollState = rememberScrollState()
                val horizontal = orientation == ToolbarOrientation.HORIZONTAL
                Box(
                    Modifier
                        .testTag(tag)
                        .background(Color.White)
                        .size(if (horizontal) 200.dp else 40.dp, if (horizontal) 40.dp else 200.dp)
                        .toolbarScrollFade(scrollState, orientation, length = 20.dp)
                        .then(
                            if (horizontal) {
                                Modifier.horizontalScroll(scrollState)
                            } else {
                                Modifier.verticalScroll(scrollState)
                            },
                        ),
                ) {
                    Box(
                        Modifier
                            .size(if (horizontal) 600.dp else 40.dp, if (horizontal) 40.dp else 600.dp)
                            .background(Color.Red),
                    )
                }
            }
        }
        return composeRule.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
    }

    private companion object {
        val RED = Color.Red.toArgb()
    }
}
