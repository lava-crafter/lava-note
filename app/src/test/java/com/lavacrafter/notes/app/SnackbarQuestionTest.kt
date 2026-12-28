// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SnackbarQuestionTest {
    @get:Rule
    val compose = createComposeRule()

    private var inView by mutableStateOf(true)
    private var answer: Boolean? = null

    private fun ask() {
        val host = SnackbarHostState()
        compose.setContent {
            SnackbarHost(host)
            LaunchedEffect(Unit) { answer = host.ask("Open?", "Yes", 10_000L) { inView } }
        }
        compose.waitForIdle()
    }

    @Test
    fun underADialogTheTimeDoesNotRunOut() {
        inView = false
        ask()
        compose.mainClock.advanceTimeBy(60_000)
        compose.runOnIdle { assertEquals(null, answer) }
        compose.runOnIdle { inView = true }
        compose.mainClock.advanceTimeBy(9_000)
        compose.runOnIdle { assertEquals(null, answer) }
        compose.onNodeWithText("Yes").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(true, answer) }
    }

    @Test
    fun noAnswerInTimeIsANo() {
        ask()
        compose.mainClock.advanceTimeBy(9_000)
        compose.runOnIdle { assertEquals(null, answer) }
        compose.mainClock.advanceTimeBy(2_000)
        compose.runOnIdle { assertEquals(false, answer) }
    }
}
