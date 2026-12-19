// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class StepSliderTest {
    @Test
    fun theButtonsMoveToTheNextMark() {
        assertEquals(0.5f, steppedSliderValue(0.43f, 0f..1f, 10, 1), 1e-6f)
        assertEquals(0.4f, steppedSliderValue(0.43f, 0f..1f, 10, -1), 1e-6f)
    }

    @Test
    fun fromAMarkTheyMoveOneWholeStep() {
        assertEquals(0.6f, steppedSliderValue(0.5f, 0f..1f, 10, 1), 1e-6f)
        assertEquals(0.4f, steppedSliderValue(0.5f, 0f..1f, 10, -1), 1e-6f)
        // A value a hair off a mark counts as on it.
        assertEquals(0.6f, steppedSliderValue(0.49999f, 0f..1f, 10, 1), 1e-6f)
    }

    @Test
    fun theyStopAtTheEnds() {
        assertEquals(1f, steppedSliderValue(1f, 0f..1f, 10, 1), 1e-6f)
        assertEquals(0f, steppedSliderValue(0f, 0f..1f, 10, -1), 1e-6f)
    }

    @Test
    fun marksDivideTheRangeNotZeroToOne() {
        assertEquals(0.3f, steppedSliderValue(0.25f, 0f..0.9f, 9, 1), 1e-6f)
        assertEquals(0.9f, steppedSliderValue(0.85f, 0f..0.9f, 9, 1), 1e-6f)
    }
}
