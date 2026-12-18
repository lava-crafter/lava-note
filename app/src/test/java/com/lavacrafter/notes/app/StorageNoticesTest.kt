// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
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
class StorageNoticesTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun theRepairNoticeNamesTheNotesAndCanBeDismissed() {
        var dismissed = 0
        composeRule.setContent { RepairLossesNotice(listOf("Algebra", "Physics"), onDismiss = { dismissed += 1 }) }

        composeRule.onNodeWithText("Algebra, Physics", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("repair-losses-action-dismiss").performClick()

        assertEquals(1, dismissed)
    }
}
