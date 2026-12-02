// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.page

import org.junit.Assert.assertEquals
import org.junit.Test

class CanvasRoutePageActionsTest {
    @Test
    fun moveDestinationStaysAtTargetWhenMovingForward() {
        assertEquals(5, pageMoveDestinationIndex(sourcePageIndex = 2, targetPageIndex = 5))
    }

    @Test
    fun moveDestinationInsertsAfterTargetWhenMovingBackward() {
        assertEquals(3, pageMoveDestinationIndex(sourcePageIndex = 5, targetPageIndex = 2))
    }

    @Test
    fun moveDestinationInsertsAfterTargetForAdjacentBackwardMove() {
        assertEquals(5, pageMoveDestinationIndex(sourcePageIndex = 5, targetPageIndex = 4))
    }
}
