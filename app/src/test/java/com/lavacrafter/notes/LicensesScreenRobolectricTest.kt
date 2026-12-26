// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.lavacrafter.notes.app.LavaNoteTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LicensesScreenRobolectricTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun aComponentOpensItsTextAndBackReturnsToTheListThenLeaves() {
        var left = 0
        compose.setContent { LavaNoteTheme(SettingsUiState()) { LicensesScreen(onNavigateBack = { left++ }) } }
        waitFor("Lava Note")
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("commonmark-java"))
        compose.onNodeWithText("commonmark-java").performClick()
        waitFor("Atlassian")
        compose.onNodeWithText("Atlassian", substring = true).assertIsDisplayed()

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        waitFor("Lava Note")
        assertEquals(0, left)
    }

    @Test
    fun everyComponentHasItsText() {
        val components = licensedComponents(compose.activity)
        assertEquals(components.size, components.map { it.name }.toSet().size)
        components.forEach { component ->
            assertTrue(component.name, licenseParagraphs(compose.activity, component).sumOf(String::length) > 500)
        }
    }

    private fun waitFor(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }
}
