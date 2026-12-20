// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.entryProvider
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
class LavaNavDisplayRobolectricTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var navigator: AppNavigator

    private fun tag(key: AppKey) = when (key) {
        AppKey.Home -> "home"
        AppKey.Tasks -> "tasks"
        AppKey.Settings -> "settings"
        AppKey.Workspace -> "workspace"
        is AppKey.TaskFolder -> "task-folder"
    }

    private fun show(vararg start: AppKey) {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                navigator = remember { AppNavigator(NavBackStack(*start)) }
                LavaNavDisplay(
                    backStack = navigator.backStack,
                    onBack = navigator::back,
                    // The same metadata as the app's workspace entry.
                    entryProvider = entryProvider {
                        entry<AppKey.Home> { Box(Modifier.fillMaxSize().testTag(tag(it))) }
                        entry<AppKey.Tasks> { Box(Modifier.fillMaxSize().testTag(tag(it))) }
                        entry<AppKey.Settings> { Box(Modifier.fillMaxSize().testTag(tag(it))) }
                        entry<AppKey.Workspace>(metadata = WithoutTransition) { Box(Modifier.fillMaxSize().testTag(tag(it))) }
                    },
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun shown(key: AppKey) = composeRule.onAllNodesWithTag(tag(key)).fetchSemanticsNodes().size

    @Test
    fun backSwipeToHomeDoesNotShrinkTheScreen() = assertBackSwipeKeepsSize(listOf(AppKey.Tasks), AppKey.Home)

    @Test
    fun backSwipeToWorkspaceDoesNotShrinkTheScreen() =
        assertBackSwipeKeepsSize(listOf(AppKey.Workspace, AppKey.Tasks), AppKey.Workspace)

    private fun assertBackSwipeKeepsSize(path: List<AppKey>, target: AppKey) {
        show(AppKey.Home)
        path.forEach { key -> composeRule.runOnIdle { navigator.open(key) } }
        composeRule.waitForIdle()
        val full = composeRule.onAllNodesWithTag(tag(AppKey.Tasks)).fetchSemanticsNodes().single().boundsInRoot

        val dispatcher = composeRule.activity.onBackPressedDispatcher
        fun event(progress: Float) = BackEventCompat(0f, 100f, progress, BackEventCompat.EDGE_LEFT)
        composeRule.runOnIdle { dispatcher.dispatchOnBackStarted(event(0f)) }
        composeRule.waitForIdle()
        composeRule.runOnIdle { dispatcher.dispatchOnBackProgressed(event(0.5f)) }
        composeRule.waitForIdle()

        // The gesture really is in progress: the screen behind is already composed.
        assertTrue(shown(target) > 0)
        composeRule.onAllNodesWithTag(tag(AppKey.Tasks)).fetchSemanticsNodes().forEach { assertEquals(full, it.boundsInRoot) }

        composeRule.runOnIdle { dispatcher.onBackPressed() }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(target, navigator.current) }
    }

    /** Runs [change] and counts the frames until [from] is no longer drawn. */
    private fun framesUntilGone(from: AppKey, change: () -> Unit): Int {
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread {
            change()
            Snapshot.sendApplyNotifications()
        }
        var frames = 0
        while (shown(from) > 0 && frames < 120) {
            composeRule.mainClock.advanceTimeByFrame()
            frames++
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        return frames
    }

    @Test
    fun workspaceSwitchesInAndOutWithoutAnimation() {
        show(AppKey.Home)
        val counts = listOf(
            framesUntilGone(AppKey.Home) { navigator.open(AppKey.Workspace) },
            framesUntilGone(AppKey.Workspace) { navigator.open(AppKey.Tasks) },
            framesUntilGone(AppKey.Tasks) { navigator.back() },
            framesUntilGone(AppKey.Workspace) { navigator.returnFromWorkspace() },
        )
        // Only the frames NavDisplay takes to settle a change; an animation takes many more.
        counts.forEach { assertTrue("frames: $counts", it <= SWITCH_FRAMES) }
        assertEquals(1, shown(AppKey.Home))
    }

    @Test
    fun otherDestinationsAnimateBothWays() {
        show(AppKey.Home)
        val counts = listOf(
            framesUntilGone(AppKey.Home) { navigator.open(AppKey.Settings) },
            framesUntilGone(AppKey.Settings) { navigator.back() },
        )
        counts.forEach { assertTrue("frames: $counts", it > 2 * SWITCH_FRAMES) }
        assertEquals(1, shown(AppKey.Home))
    }

    private companion object {
        const val SWITCH_FRAMES = 5
    }
}
