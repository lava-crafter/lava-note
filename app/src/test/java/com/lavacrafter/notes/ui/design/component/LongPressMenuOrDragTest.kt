// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h400dp-mdpi")
class LongPressMenuOrDragTest {
    @get:Rule
    val compose = createComposeRule()

    /** What the gesture reported, without the moves. */
    private fun calls(gesture: TouchInjectionScope.() -> Unit): List<String> {
        val calls = mutableListOf<String>()
        compose.setContent {
            Box(
                Modifier.size(200.dp).testTag("target").longPressMenuOrDrag(
                    onLongPress = { calls += "press"; true },
                    onMenu = { calls += "menu" },
                    onDragStart = { calls += "start" },
                    onDrag = {},
                    onDragEnd = { calls += "end" },
                    onDragCancel = { calls += "cancel" },
                )
            )
        }
        compose.onNodeWithTag("target").performTouchInput(gesture)
        return compose.runOnIdle { calls.toList() }
    }

    private fun TouchInjectionScope.longPress() {
        down(center)
        advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
    }

    private fun TouchInjectionScope.drag() {
        longPress()
        moveBy(Offset(60f, 0f))
    }

    @Test
    fun releasedInPlaceItOpensTheMenu() =
        assertEquals(listOf("press", "menu"), calls { longPress(); up() })

    @Test
    fun releasedAfterMovingItDrops() =
        assertEquals(listOf("press", "start", "end"), calls { drag(); up() })

    @Test
    fun aDragThatTheSystemCancelsIsNoDrop() =
        assertEquals(listOf("press", "start", "cancel"), calls { drag(); cancel() })

    @Test
    fun aLongPressThatTheSystemCancelsOpensNoMenu() =
        assertEquals(listOf("press"), calls { longPress(); cancel() })
}
