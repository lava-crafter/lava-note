// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.history

import com.lavacrafter.notes.ink.HistoryInvalidationScope
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasHistoryRedrawBridgeTest {
    @Test
    fun immediateRedrawPublishesContentInvalidationWithoutAView() {
        var invalidations = 0
        val bridge = CanvasHistoryRedrawBridge(
            historyCanvasViewProvider = { null },
            onContentInvalidated = { invalidations += 1 },
        )

        bridge.requestRedraw(
            reason = "undo",
            immediate = true,
            invalidationScope = HistoryInvalidationScope.Full,
        )

        assertEquals(1, invalidations)
    }

    @Test
    fun closedBridgeDoesNotPublishToAnObsoleteSceneCoordinator() {
        var invalidations = 0
        val bridge = CanvasHistoryRedrawBridge(
            historyCanvasViewProvider = { null },
            onContentInvalidated = { invalidations += 1 },
        )
        bridge.close()

        bridge.requestRedraw(reason = "late", immediate = true)

        assertEquals(0, invalidations)
    }
}
