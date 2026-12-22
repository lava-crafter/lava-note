// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.data.ColorFamily
import com.lavacrafter.notes.data.UiShapeProfile
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import com.lavacrafter.notes.ui.design.LavaTheme
import com.lavacrafter.notes.ui.design.component.LavaNavigationItem
import com.lavacrafter.notes.ui.design.lavaColorScheme
import com.lavacrafter.notes.ui.design.lavaThemeProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w900dp-h700dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppNavigationChromeRobolectricTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var navigator: AppNavigator
    private var contentInstance: Any? = null
    private val width = androidx.compose.runtime.mutableStateOf(LavaWindowWidthClass.COMPACT)

    private fun show(initial: LavaWindowWidthClass) {
        width.value = initial
        compose.setContent {
            LavaTheme(lavaColorScheme(false, ColorFamily.ORANGE), lavaThemeProfile(UiShapeProfile.EXPRESSIVE)) {
                navigator = remember { AppNavigator(TopLevel.Home) }
                AppNavigationChrome(navigator, LavaWindowClass(width.value)) {
                    contentInstance = remember { Any() }
                    Box(Modifier.fillMaxSize().testTag("content"))
                }
            }
        }
        compose.waitForIdle()
    }

    private fun exists(tag: String) = compose.onAllNodesWithTagCount(tag) > 0

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTagCount(tag: String) =
        onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().size

    @Test
    fun narrowWindowsGetABottomBarWithoutSettings() {
        show(LavaWindowWidthClass.COMPACT)
        assertEquals(true, exists(AutomationTags.appNavBar))
        assertEquals(false, exists(AutomationTags.appNavRail))
        listOf(AutomationTags.appNavRecent, AutomationTags.appNavHome, AutomationTags.appNavTasks)
            .forEach { assertEquals(it, true, exists(it)) }
        assertEquals(false, exists(AutomationTags.appNavSettings))
    }

    @Test
    fun windowsFrom600dpGetARailWithSettings() {
        show(LavaWindowWidthClass.MEDIUM)
        listOf(LavaWindowWidthClass.MEDIUM, LavaWindowWidthClass.EXPANDED).forEach { next ->
            compose.runOnIdle { width.value = next }
            compose.waitForIdle()
            assertEquals(true, exists(AutomationTags.appNavRail))
            assertEquals(false, exists(AutomationTags.appNavBar))
            listOf(AutomationTags.appNavRecent, AutomationTags.appNavHome, AutomationTags.appNavTasks, AutomationTags.appNavSettings)
                .forEach { assertEquals(it, true, exists(it)) }
        }
    }

    @Test
    fun theSelectedItemFollowsTheCurrentDestinationAndClicksSelect() {
        show(LavaWindowWidthClass.MEDIUM)
        compose.onNodeWithTag(AutomationTags.appNavHome).assertIsSelected()
        compose.onNodeWithTag(AutomationTags.appNavTasks).assertIsNotSelected()
        compose.onNodeWithTag(AutomationTags.appNavTasks).performClick()
        compose.runOnIdle { assertEquals(TopLevel.Tasks, navigator.currentTab) }
        compose.onNodeWithTag(AutomationTags.appNavTasks).assertIsSelected()
        compose.onNodeWithTag(AutomationTags.appNavHome).assertIsNotSelected()
        compose.onNodeWithTag(AutomationTags.appNavSettings).performClick()
        compose.runOnIdle { assertEquals(TopLevel.Settings, navigator.currentTab) }
        compose.onNodeWithTag(AutomationTags.appNavSettings).assertIsSelected()
    }

    @Test
    fun neitherShowsInTheWorkspaceAndSwitchingFormsKeepsTheNavigation() {
        show(LavaWindowWidthClass.COMPACT)
        compose.runOnIdle { navigator.open(AppKey.Workspace) }
        listOf(LavaWindowWidthClass.COMPACT, LavaWindowWidthClass.EXPANDED).forEach { next ->
            compose.runOnIdle { width.value = next }
            compose.waitForIdle()
            assertEquals(false, exists(AutomationTags.appNavRail))
            assertEquals(false, exists(AutomationTags.appNavBar))
        }
        // A task folder over a destination keeps the navigation; resizing keeps the stacks.
        compose.runOnIdle { navigator.open(AppKey.TaskFolder(1)) }
        compose.waitForIdle()
        assertEquals(true, exists(AutomationTags.appNavRail))
        compose.runOnIdle { width.value = LavaWindowWidthClass.COMPACT }
        compose.waitForIdle()
        assertEquals(true, exists(AutomationTags.appNavBar))
        assertEquals(listOf(AppKey.Home, AppKey.Workspace, AppKey.TaskFolder(1)), navigator.displayed)
    }

    /** The activity handles rotation itself, so a content that is thrown away loses even its saved state. */
    @Test
    fun switchingFormsKeepsTheContentAndItsState() {
        show(LavaWindowWidthClass.COMPACT)
        val first = contentInstance
        listOf(LavaWindowWidthClass.EXPANDED, LavaWindowWidthClass.COMPACT).forEach { next ->
            compose.runOnIdle { width.value = next }
            compose.runOnIdle { assertSame(first, contentInstance) }
        }
        compose.runOnIdle { navigator.open(AppKey.Workspace) }
        compose.runOnIdle { width.value = LavaWindowWidthClass.EXPANDED }
        compose.runOnIdle { assertSame(first, contentInstance) }
    }

    @Test
    fun theSelectedIndicatorTakesTheThemeShape() {
        var indicator = Color.Unspecified
        compose.setContent {
            androidx.compose.foundation.layout.Row(Modifier.background(Color.White)) {
                listOf(UiShapeProfile.SQUARE, UiShapeProfile.EXPRESSIVE).forEach { profile ->
                    LavaTheme(lavaColorScheme(false, ColorFamily.ORANGE), lavaThemeProfile(profile)) {
                        indicator = MaterialTheme.colorScheme.secondaryContainer
                        LavaNavigationItem(
                            selected = true,
                            onClick = {},
                            icon = Icons.Outlined.Home,
                            label = "Home",
                            modifier = Modifier.testTag("item-$profile"),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        fun pixels(profile: UiShapeProfile): Pair<Int, Int> {
            val image = compose.onNodeWithTag("item-$profile").captureToImage().asAndroidBitmap()
            return image.getPixel(1, 1) to image.getPixel(image.width / 2, image.height - 2)
        }
        val (squareCorner, squareEdge) = pixels(UiShapeProfile.SQUARE)
        assertEquals(indicator.toArgb(), squareCorner)
        assertEquals(indicator.toArgb(), squareEdge)
        val (roundCorner, roundEdge) = pixels(UiShapeProfile.EXPRESSIVE)
        assertNotEquals(indicator.toArgb(), roundCorner)
        assertEquals(indicator.toArgb(), roundEdge)
    }
}
