// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.*
import com.lavacrafter.notes.app.returnFromWorkspace
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TaskReturnNavigationTest {
    @get:Rule val compose = createComposeRule()
    private fun host(): NavHostController {
        lateinit var nav: NavHostController
        compose.setContent {
            nav = rememberNavController()
            NavHost(nav, "home") {
                composable("home") { }
                composable("tasks") { }
                composable("task-folder") { }
                composable("workspace") { }
            }
        }
        compose.waitForIdle()
        return nav
    }
    @Test fun emptyWorkspaceReturnsToTasksWithSameSavedContextEntry() {
        val nav = host()
        compose.runOnIdle {
            nav.navigate("tasks")
            val taskEntry = nav.currentBackStackEntry!!
            taskEntry.savedStateHandle["search"] = "needle"
            taskEntry.savedStateHandle["editor"] = "same-editor-session"
            nav.navigate("workspace")
            returnFromWorkspace(nav)
            assertEquals("tasks", nav.currentDestination!!.route)
            assertSame(taskEntry, nav.currentBackStackEntry)
            assertEquals("needle", nav.currentBackStackEntry!!.savedStateHandle.get<String>("search"))
            assertEquals("same-editor-session", nav.currentBackStackEntry!!.savedStateHandle.get<String>("editor"))
        }
    }
    @Test fun folderOriginReturnsToFolderThenTasksInsteadOfSkippingToHome() {
        val nav = host()
        compose.runOnIdle {
            nav.navigate("tasks"); nav.navigate("task-folder"); nav.navigate("workspace")
            returnFromWorkspace(nav)
            assertEquals("task-folder", nav.currentDestination!!.route)
            nav.popBackStack()
            assertEquals("tasks", nav.currentDestination!!.route)
        }
    }
    @Test fun homeOriginStillReturnsToHome() {
        val nav = host()
        compose.runOnIdle {
            nav.navigate("workspace"); returnFromWorkspace(nav)
            assertEquals("home", nav.currentDestination!!.route)
        }
    }
}
