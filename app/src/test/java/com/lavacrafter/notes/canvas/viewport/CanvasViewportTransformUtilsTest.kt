// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.viewport

import android.graphics.Rect
import androidx.compose.ui.geometry.Rect as ComposeRect
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasViewportTransformUtilsTest {
    @Test
    fun maskOcclusionsAreClippedToTheVisiblePage() {
        val page = Rect(10, 20, 110, 120)

        assertEquals(
            listOf(
                Rect(10, 30, 20, 40),
                Rect(90, 100, 110, 120),
            ),
            page.clipInProgressStrokeMaskOcclusions(
                listOf(
                    Rect(0, 30, 20, 40),
                    Rect(90, 100, 140, 140),
                    Rect(0, 0, 5, 5),
                ),
            ),
        )
    }

    @Test
    fun composeBoundsBecomeAnEnclosingPixelRect() {
        assertEquals(
            Rect(10, 20, 31, 41),
            ComposeRect(10.2f, 20.1f, 30.8f, 40.9f).toInProgressStrokeMaskBounds(),
        )
    }

    @Test
    fun overlappingOcclusionsRemainMasked() {
        val unioned = unionInProgressStrokeMaskOcclusions(
            listOf(
                Rect(20, 20, 60, 60),
                Rect(40, 40, 80, 80),
            ),
        )

        assertTrue(unioned.any { it.contains(30, 30) })
        assertTrue(unioned.any { it.contains(50, 50) })
        assertTrue(unioned.any { it.contains(70, 70) })
        unioned.forEachIndexed { index, bounds ->
            unioned.drop(index + 1).forEach { other ->
                assertFalse(Rect.intersects(bounds, other))
            }
        }
    }
}
