// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.lavacrafter.notes.app.HOME_ROUTE
import com.lavacrafter.notes.app.LavaNavHost
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.app.TASKS_ROUTE
import com.lavacrafter.notes.app.WORKSPACE_ROUTE
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.ui.design.component.LavaMenu
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Back through the real system: key and edge swipe. Uses an empty activity and no app data. */
class BackNavigationDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)

    @Test
    fun swipeToHomeKeepsScreenSize() = assertSwipeKeepsScreenSize(listOf(TASKS_ROUTE), HOME_ROUTE)

    @Test
    fun swipeToWorkspaceKeepsScreenSize() =
        assertSwipeKeepsScreenSize(listOf(WORKSPACE_ROUTE, TASKS_ROUTE), WORKSPACE_ROUTE)

    @Test
    fun backKeyClosesSubmenuThenMenu() = assertClosesSubmenuThenMenu { device.pressBack() }

    @Test
    fun backSwipeClosesSubmenuThenMenu() {
        assumeGestureNavigation()
        assertClosesSubmenuThenMenu { swipeBack {} }
    }

    private fun assertSwipeKeepsScreenSize(path: List<String>, target: String) {
        assumeGestureNavigation()
        assumeTrue("predictive back is on by default from Android 16", Build.VERSION.SDK_INT >= 36)
        lateinit var nav: NavHostController
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                nav = rememberNavController()
                LavaNavHost(nav) {
                    listOf(HOME_ROUTE, WORKSPACE_ROUTE, TASKS_ROUTE).forEach { route ->
                        composable(route) { Box(Modifier.fillMaxSize().testTag(route)) }
                    }
                }
            }
        }
        path.forEach { route -> compose.runOnIdle { nav.navigate(route) } }
        compose.waitForIdle()
        val full = compose.onNodeWithTag(TASKS_ROUTE).fetchSemanticsNode().boundsInRoot

        swipeBack {
            compose.waitForIdle()
            assertTrue("swipe is in progress", compose.onAllNodesWithTag(target).fetchSemanticsNodes().isNotEmpty())
            compose.onAllNodesWithTag(TASKS_ROUTE).fetchSemanticsNodes().forEach { assertEquals(full, it.boundsInRoot) }
        }
        compose.waitUntil(5_000) { nav.currentDestination?.route == target }
    }

    private fun assertClosesSubmenuThenMenu(back: () -> Unit) {
        var expanded by mutableStateOf(true)
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.size(320.dp)) {
                    LavaMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                        actions = listOf(
                            LavaContextAction(
                                id = "add",
                                label = "Add",
                                onClick = {},
                                children = listOf(LavaContextAction("child", "Child", onClick = {})),
                            ),
                        ),
                    )
                }
            }
        }
        compose.onNodeWithTag("lava-menu-item:add").performClick()
        compose.onNodeWithTag("lava-menu-item:child").assertIsDisplayed()
        SystemClock.sleep(500) // let the popup window take focus

        back()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("lava-menu-item:child").fetchSemanticsNodes().isEmpty() }
        SystemClock.sleep(500)
        compose.runOnIdle { assertEquals("menu stays open", true, expanded) }
        compose.onNodeWithTag("lava-menu-item:add").assertIsDisplayed()

        back()
        compose.waitUntil(5_000) { !expanded }
    }

    private fun assumeGestureNavigation() = assumeTrue(
        "gesture navigation is on",
        Settings.Secure.getInt(instrumentation.targetContext.contentResolver, "navigation_mode", 0) == 2,
    )

    /** Swipes in from the right edge, low enough to miss the menus, and runs [whileHeld] before lifting. */
    private fun swipeBack(whileHeld: () -> Unit) {
        val start = SystemClock.uptimeMillis()
        val y = device.displayHeight * 0.6f
        val right = device.displayWidth - 1f
        val distance = device.displayWidth * 0.4f
        fun send(action: Int, x: Float) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            instrumentation.uiAutomation.injectInputEvent(event, true)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, right)
        var x = right
        try {
            for (step in 1..20) {
                x = right - distance * step / 20
                send(MotionEvent.ACTION_MOVE, x)
                SystemClock.sleep(16)
            }
            SystemClock.sleep(300)
            whileHeld()
        } finally {
            send(MotionEvent.ACTION_UP, x)
        }
    }
}
