// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A press on a page focuses its pane and still reaches what was pressed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WorkspacePaneFocusTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aPressFocusesFirstAndStillReachesThePageUnderTheFrame() {
        val events = mutableListOf<String>()
        compose.setContent {
            Box(Modifier.size(200.dp)) {
                Box(Modifier.fillMaxSize().onPressWithin { events += "focus" }) {
                    Box(Modifier.fillMaxSize().testTag("page").clickable { events += "page" })
                }
                PaneFocusFrame()
            }
        }
        compose.onNodeWithTag("page").performTouchInput { click(topLeft) }
        compose.runOnIdle { assertEquals(listOf("focus", "page"), events) }
        compose.onNodeWithTag("page").performMouseInput { click(center) }
        compose.runOnIdle { assertEquals(listOf("focus", "page", "focus", "page"), events) }
    }
}
