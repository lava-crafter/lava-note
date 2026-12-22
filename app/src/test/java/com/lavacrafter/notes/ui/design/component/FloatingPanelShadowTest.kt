// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h400dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FloatingPanelShadowTest {
    @get:Rule
    val compose = createComposeRule()

    private val progress = mutableFloatStateOf(0f)

    /** How much darker than the white page the panel's shadow makes the pixel just below or above it. */
    private fun shadowAt(p: Float, sheet: Boolean): Int {
        compose.runOnIdle { progress.floatValue = p }
        val image = compose.onNodeWithTag("page").captureToImage().asAndroidBitmap()
        // The card (100..300) is still at its full size below its top edge; the sheet has slid down.
        val y = if (sheet) (100 + (1f - p) * 200 * 0.25f).toInt() - 2 else (100 + 200 * (0.85f + 0.15f * p)).toInt() + 3
        return 255 - (image.getPixel(200, y) and 0xFF)
    }

    private fun show(sheet: Boolean) = compose.setContent {
        Box(Modifier.size(400.dp).background(Color.White).testTag("page")) {
            Box(Modifier.offset(100.dp, 100.dp)) { FloatingPanelSurface(
                progress = { progress.floatValue },
                sheet = sheet,
                transformOrigin = { TransformOrigin(0.5f, 0f) },
                shape = RoundedCornerShape(16.dp),
                containerColor = Color.White,
            ) { Spacer(Modifier.size(200.dp)) } }
        }
    }

    private fun assertShadowGrowsWithThePanel(sheet: Boolean) {
        show(sheet)
        val shadows = listOf(0f, 0.5f, 0.9f, 1f).map { shadowAt(it, sheet) }
        assertEquals("a closed panel has no shadow: $shadows", 0, shadows[0])
        assertTrue("no shadow while the panel opens: $shadows", shadows[1] > 0)
        assertTrue("the shadow jumps at the end: $shadows", shadows[2] * 2 >= shadows[3])
    }

    @Test
    fun theShadowOfACardOpensWithIt() = assertShadowGrowsWithThePanel(sheet = false)

    @Test
    fun theShadowOfASheetOpensWithIt() = assertShadowGrowsWithThePanel(sheet = true)

    /** White on white: anything darker inside the panel is its shadow, seen through it. */
    private fun assertNoShadowInside(sheet: Boolean) {
        show(sheet)
        for (p in listOf(0.02f, 0.1f, 0.3f, 0.6f, 1f)) {
            compose.runOnIdle { progress.floatValue = p }
            val image = compose.onNodeWithTag("page").captureToImage().asAndroidBitmap()
            // Well inside the border at every size and place the panel has while it opens.
            val darkest = (160..260 step 5).minOf { y -> (130..270 step 5).minOf { x -> image.getPixel(x, y) and 0xFF } }
            assertTrue("the shadow shows through the panel at $p: $darkest", darkest >= 253)
        }
    }

    @Test
    fun noShadowShowsThroughACardThatIsStillTransparent() = assertNoShadowInside(sheet = false)

    @Test
    fun noShadowShowsThroughASheetThatIsStillTransparent() = assertNoShadowInside(sheet = true)
}
