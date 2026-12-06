// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.lavacrafter.notes.SettingsUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LavaNavHostRobolectricTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var navController: NavHostController

    @Test
    fun backSwipeToHomeDoesNotShrinkTheScreen() = assertBackSwipeKeepsSize(listOf(TASKS_ROUTE), HOME_ROUTE)

    @Test
    fun backSwipeToWorkspaceDoesNotShrinkTheScreen() =
        assertBackSwipeKeepsSize(listOf(WORKSPACE_ROUTE, TASKS_ROUTE), WORKSPACE_ROUTE)

    private fun assertBackSwipeKeepsSize(path: List<String>, target: String) {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                navController = rememberNavController()
                LavaNavHost(navController) {
                    listOf(HOME_ROUTE, WORKSPACE_ROUTE, TASKS_ROUTE).forEach { route ->
                        composable(route) { Box(Modifier.fillMaxSize().testTag(route)) }
                    }
                }
            }
        }
        path.forEach { route -> composeRule.runOnIdle { navController.navigate(route) } }
        composeRule.waitForIdle()
        val full = composeRule.onAllNodesWithTag(TASKS_ROUTE).fetchSemanticsNodes().single().boundsInRoot

        val dispatcher = composeRule.activity.onBackPressedDispatcher
        fun event(progress: Float) = BackEventCompat(0f, 100f, progress, BackEventCompat.EDGE_LEFT)
        composeRule.runOnIdle { dispatcher.dispatchOnBackStarted(event(0f)) }
        composeRule.waitForIdle()
        composeRule.runOnIdle { dispatcher.dispatchOnBackProgressed(event(0.5f)) }
        composeRule.waitForIdle()

        // The gesture really is in progress: the screen behind is already composed.
        assertTrue(composeRule.onAllNodesWithTag(target).fetchSemanticsNodes().isNotEmpty())
        composeRule.onAllNodesWithTag(TASKS_ROUTE).fetchSemanticsNodes().forEach { assertEquals(full, it.boundsInRoot) }

        composeRule.runOnIdle { dispatcher.onBackPressed() }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(target, navController.currentDestination?.route) }
    }
}
