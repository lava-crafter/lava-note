// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryViewportMotionTest {
    @Test
    fun recentFiniteMotionHasDirectionalBucket() {
        val motion = HistoryViewportMotion(100f, -50f, 10L)

        assertTrue(motion.isReliable)
        assertNotEquals(0, motion.directionBucket)
    }

    @Test
    fun staleOrStationaryMotionIsUnreliable() {
        assertFalse(HistoryViewportMotion(100f, 0f, 251L).isReliable)
        assertFalse(HistoryViewportMotion.Unreliable.isReliable)
    }
}
