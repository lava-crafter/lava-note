// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.entryProvider
import com.lavacrafter.notes.SettingsUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LavaNavDisplayRobolectricTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var navigator: AppNavigator

    private fun tag(key: AppKey) = when (key) {
        AppKey.Recent -> "recent"
        AppKey.Home -> "home"
        AppKey.Tasks -> "tasks"
        AppKey.Settings -> "settings"
        AppKey.Workspace -> "workspace"
        is AppKey.TaskFolder -> "task-folder"
    }

    private fun show(start: TopLevel = TopLevel.Home) {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                navigator = remember { AppNavigator(start) }
                LavaNavDisplay(
                    allKeys = navigator.allKeys,
                    shownKeys = navigator.displayed,
                    onBack = navigator::back,
                    // The same metadata as the app's entries.
                    entryProvider = entryProvider {
                        entry<AppKey.Recent>(metadata = topLevelRoot(TopLevel.Recent)) { Box(Modifier.fillMaxSize().testTag(tag(it))) }
                        entry<AppKey.Home>(metadata = topLevelRoot(TopLevel.Home)) { Box(Modifier.fillMaxSize().testTag(tag(it))) }
                        entry<AppKey.Tasks>(metadata = topLevelRoot(TopLevel.Tasks)) { Box(Modifier.fillMaxSize().testTag(tag(it))) }
                        entry<AppKey.Settings>(metadata = topLevelRoot(TopLevel.Settings)) { Box(Modifier.fillMaxSize().testTag(tag(it))) }
                        entry<AppKey.TaskFolder> { Box(Modifier.fillMaxSize().testTag(tag(it))) }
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
    fun backSwipeWithinADestinationDoesNotShrinkTheScreen() =
        assertBackSwipeKeepsSize(listOf(AppKey.Tasks, AppKey.TaskFolder(1)), AppKey.Tasks, top = AppKey.TaskFolder(1))

    @Test
    fun backSwipeToWorkspaceDoesNotShrinkTheScreen() =
        assertBackSwipeKeepsSize(listOf(AppKey.Workspace, AppKey.Tasks), AppKey.Workspace)

    private fun assertBackSwipeKeepsSize(path: List<AppKey>, target: AppKey, top: AppKey = AppKey.Tasks) {
        show()
        path.forEach { key -> composeRule.runOnIdle { navigator.open(key) } }
        composeRule.waitForIdle()
        val full = composeRule.onAllNodesWithTag(tag(top)).fetchSemanticsNodes().single().boundsInRoot

        val dispatcher = composeRule.activity.onBackPressedDispatcher
        fun event(progress: Float) = BackEventCompat(0f, 100f, progress, BackEventCompat.EDGE_LEFT)
        composeRule.runOnIdle { dispatcher.dispatchOnBackStarted(event(0f)) }
        composeRule.waitForIdle()
        composeRule.runOnIdle { dispatcher.dispatchOnBackProgressed(event(0.5f)) }
        composeRule.waitForIdle()

        // The gesture really is in progress: the screen behind is already composed.
        assertTrue(shown(target) > 0)
        composeRule.onAllNodesWithTag(tag(top)).fetchSemanticsNodes().forEach { assertEquals(full, it.boundsInRoot) }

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

    /** Runs [change] and records the left edge of [to] in every frame until [from] is no longer drawn. */
    private fun leftEdgesWhileSwitching(from: AppKey, to: AppKey, change: () -> Unit): List<Float> {
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread {
            change()
            Snapshot.sendApplyNotifications()
        }
        val edges = mutableListOf<Float>()
        var frames = 0
        while (shown(from) > 0 && frames < 120) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onAllNodesWithTag(tag(to)).fetchSemanticsNodes().forEach { edges += it.boundsInRoot.left }
            frames++
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        return edges
    }

    @Test
    fun switchingTopLevelDestinationsFadesWithoutSliding() {
        show()
        val forward = leftEdgesWhileSwitching(AppKey.Home, AppKey.Tasks) { navigator.selectTab(TopLevel.Tasks) }
        val sideways = leftEdgesWhileSwitching(AppKey.Tasks, AppKey.Settings) { navigator.selectTab(TopLevel.Settings) }
        val back = leftEdgesWhileSwitching(AppKey.Settings, AppKey.Home) { navigator.back() }
        listOf(forward, sideways, back).forEach { edges ->
            // It animates (many frames), and the incoming screen never moves.
            assertTrue("edges: $edges", edges.size > 2 * SWITCH_FRAMES)
            edges.forEach { assertEquals("edges: $edges", 0f, it) }
        }
    }

    /** Both screens and the frames between them are one colour, so the window behind never shows. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun switchingTopLevelDestinationsNeverShowsTheWindowBehind() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                navigator = remember { AppNavigator(TopLevel.Home) }
                Box(Modifier.fillMaxSize().background(Color.Red).testTag("window")) {
                    LavaNavDisplay(
                        allKeys = navigator.allKeys,
                        shownKeys = navigator.displayed,
                        onBack = navigator::back,
                        entryProvider = { key: AppKey ->
                            NavEntry(key, metadata = topLevelRoot(key)) {
                                Box(Modifier.fillMaxSize().background(Color.White).testTag(tag(it)))
                            }
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()
        fun assertCovered(from: AppKey, change: () -> Unit) {
            composeRule.mainClock.autoAdvance = false
            composeRule.runOnUiThread {
                change()
                Snapshot.sendApplyNotifications()
            }
            var frames = 0
            while (shown(from) > 0 && frames < 120) {
                composeRule.mainClock.advanceTimeByFrame()
                val image = composeRule.onNodeWithTag("window").captureToImage()
                val pixel = image.toPixelMap()[image.width / 2, image.height / 2]
                assertEquals("frame $frames from $from", Color.White, pixel)
                frames++
            }
            assertTrue("frames: $frames", frames > 2 * SWITCH_FRAMES)
            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()
        }
        assertCovered(AppKey.Home) { navigator.selectTab(TopLevel.Tasks) }
        assertCovered(AppKey.Tasks) { navigator.selectTab(TopLevel.Settings) }
        assertCovered(AppKey.Settings) { navigator.back() }
        assertCovered(AppKey.Home) { navigator.selectTab(TopLevel.Recent) }
        assertCovered(AppKey.Recent) { navigator.selectTab(TopLevel.Home) }
    }

    @Test
    fun openingADestinationWithinATopLevelOneStillSlides() {
        show()
        composeRule.runOnIdle { navigator.selectTab(TopLevel.Tasks) }
        composeRule.waitForIdle()
        val edges = leftEdgesWhileSwitching(AppKey.Tasks, AppKey.TaskFolder(1)) { navigator.open(AppKey.TaskFolder(1)) }
        assertTrue("edges: $edges", edges.any { it > 0f })
    }

    @Test
    fun workspaceSwitchesInAndOutWithoutAnimation() {
        show()
        val counts = listOf(
            framesUntilGone(AppKey.Home) { navigator.open(AppKey.Workspace) },
            // A shortcut to Tasks over the workspace, then back to it: still no animation.
            framesUntilGone(AppKey.Workspace) { navigator.openTasks(com.lavacrafter.notes.tasks.shortcuts.TaskOpenRequest()) },
            framesUntilGone(AppKey.Tasks) { navigator.back() },
            framesUntilGone(AppKey.Workspace) { navigator.returnFromWorkspace() },
        )
        // Only the frames NavDisplay takes to settle a change; an animation takes many more.
        counts.forEach { assertTrue("frames: $counts", it <= SWITCH_FRAMES) }
        assertEquals(1, shown(AppKey.Home))
    }

    @Test
    fun otherDestinationsAnimateBothWays() {
        show()
        val counts = listOf(
            framesUntilGone(AppKey.Home) { navigator.open(AppKey.Settings) },
            framesUntilGone(AppKey.Settings) { navigator.back() },
            framesUntilGone(AppKey.Home) { navigator.open(AppKey.TaskFolder(1)) },
            framesUntilGone(AppKey.TaskFolder(1)) { navigator.back() },
        )
        counts.forEach { assertTrue("frames: $counts", it > 2 * SWITCH_FRAMES) }
        assertEquals(1, shown(AppKey.Home))
    }

    private companion object {
        const val SWITCH_FRAMES = 5
    }
}
