// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.viewport

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewportFlingLifecycleTest {
    @Test
    fun invalidatingFlingMakesItsTokenStale() {
        val lifecycle = ViewportFlingLifecycle()
        val token = lifecycle.start()

        lifecycle.invalidate()

        assertFalse(lifecycle.isCurrent(token))
    }

    @Test
    fun startingReplacementFlingMakesOldTokenStale() {
        val lifecycle = ViewportFlingLifecycle()
        val first = lifecycle.start()
        val second = lifecycle.start()

        assertFalse(lifecycle.isCurrent(first))
        assertTrue(lifecycle.isCurrent(second))
    }
}
