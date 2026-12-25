// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CurrentMinuteTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun theTimeIsReadAgainWhileShownAndOnComingBack() {
        var time = 1L
        var shown = 0L
        compose.setContent { shown = currentMinute(running = true, clock = { time }).value }
        compose.runOnIdle { assertEquals(1L, shown) }

        time = 2L
        compose.mainClock.advanceTimeBy(61_000)
        compose.runOnIdle { assertEquals(2L, shown) }

        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        time = 3L
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.runOnIdle { assertEquals(3L, shown) }
    }
}
