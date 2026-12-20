// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.serialization.NavBackStackSerializer
import androidx.savedstate.serialization.decodeFromSavedState
import androidx.savedstate.serialization.encodeToSavedState
import com.lavacrafter.notes.tasks.shortcuts.TaskOpenRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppNavigatorTest {
    private fun navigator(vararg keys: AppKey) = AppNavigator(NavBackStack(*keys))

    private fun AppNavigator.stack() = backStack.toList()

    @Test
    fun openingTheTopDestinationChangesNothing() {
        val nav = navigator(AppKey.Home, AppKey.Tasks)
        nav.open(AppKey.Tasks)
        assertEquals(listOf(AppKey.Home, AppKey.Tasks), nav.stack())
    }

    @Test
    fun openingANewDestinationPushesIt() {
        val nav = navigator(AppKey.Home)
        nav.open(AppKey.Settings)
        nav.open(AppKey.TaskFolder(3))
        assertEquals(listOf(AppKey.Home, AppKey.Settings, AppKey.TaskFolder(3)), nav.stack())
        assertEquals(AppKey.TaskFolder(3), nav.current)
    }

    @Test
    fun openingADestinationLowerDownMovesItToTheTop() {
        val nav = navigator(AppKey.Home, AppKey.Tasks, AppKey.Workspace)
        nav.open(AppKey.Tasks)
        assertEquals(listOf(AppKey.Home, AppKey.Workspace, AppKey.Tasks), nav.stack())
    }

    @Test
    fun workspaceReachedAgainThroughAFolderStaysSingle() {
        val nav = navigator(AppKey.Home, AppKey.Workspace)
        nav.open(AppKey.TaskFolder(7))
        nav.open(AppKey.Workspace)
        assertEquals(listOf(AppKey.Home, AppKey.TaskFolder(7), AppKey.Workspace), nav.stack())
        nav.open(AppKey.TaskFolder(7))
        assertEquals(listOf(AppKey.Home, AppKey.Workspace, AppKey.TaskFolder(7)), nav.stack())
    }

    @Test
    fun foldersWithDifferentIdsAreDifferentDestinations() {
        val nav = navigator(AppKey.Home, AppKey.TaskFolder(1))
        nav.open(AppKey.TaskFolder(2))
        assertEquals(listOf(AppKey.Home, AppKey.TaskFolder(1), AppKey.TaskFolder(2)), nav.stack())
    }

    @Test
    fun noSequenceOfOpensLeavesADuplicate() {
        val keys = listOf(AppKey.Home, AppKey.Tasks, AppKey.Settings, AppKey.Workspace, AppKey.TaskFolder(1), AppKey.TaskFolder(2))
        val nav = navigator(AppKey.Home)
        val random = java.util.Random(24)
        repeat(500) {
            when (random.nextInt(4)) {
                0 -> nav.back()
                1 -> nav.popTo(keys[random.nextInt(keys.size)])
                2 -> nav.openTasks(TaskOpenRequest())
                else -> nav.open(keys[random.nextInt(keys.size)])
            }
            assertEquals(nav.stack().distinct(), nav.stack())
            assertTrue(nav.stack().isNotEmpty())
        }
    }

    @Test
    fun backAtTheRootStays() {
        val nav = navigator(AppKey.Home)
        nav.back()
        assertEquals(listOf(AppKey.Home), nav.stack())
    }

    @Test
    fun backLeavesTheTopDestination() {
        val nav = navigator(AppKey.Home, AppKey.Tasks, AppKey.Settings)
        nav.back()
        assertEquals(listOf(AppKey.Home, AppKey.Tasks), nav.stack())
    }

    @Test
    fun popToLeavesEverythingAboveAnExistingDestination() {
        val nav = navigator(AppKey.Home, AppKey.Tasks, AppKey.Workspace, AppKey.TaskFolder(4))
        assertTrue(nav.popTo(AppKey.Tasks))
        assertEquals(listOf(AppKey.Home, AppKey.Tasks), nav.stack())
        assertTrue(nav.popTo(AppKey.Tasks))
        assertEquals(listOf(AppKey.Home, AppKey.Tasks), nav.stack())
        assertFalse(nav.popTo(AppKey.Settings))
        assertEquals(listOf(AppKey.Home, AppKey.Tasks), nav.stack())
    }

    @Test
    fun emptyWorkspaceReturnsToItsSource() {
        val nav = navigator(AppKey.Home, AppKey.Tasks, AppKey.Workspace)
        nav.returnFromWorkspace()
        assertEquals(listOf(AppKey.Home, AppKey.Tasks), nav.stack())
    }

    @Test
    fun emptyWorkspaceFromAFolderReturnsToTheFolderThenTasks() {
        val nav = navigator(AppKey.Home, AppKey.Tasks, AppKey.TaskFolder(5), AppKey.Workspace)
        nav.returnFromWorkspace()
        assertEquals(AppKey.TaskFolder(5), nav.current)
        nav.back()
        assertEquals(AppKey.Tasks, nav.current)
    }

    @Test
    fun emptyWorkspaceFromHomeReturnsHome() {
        val nav = navigator(AppKey.Home, AppKey.Workspace)
        nav.returnFromWorkspace()
        assertEquals(listOf(AppKey.Home), nav.stack())
    }

    @Test
    fun emptyWorkspaceAsTheOnlyDestinationBecomesHome() {
        val nav = navigator(AppKey.Workspace)
        nav.returnFromWorkspace()
        assertEquals(listOf(AppKey.Home), nav.stack())
    }

    @Test
    fun returnFromWorkspaceIgnoresOtherDestinations() {
        val nav = navigator(AppKey.Home, AppKey.Workspace, AppKey.Tasks)
        nav.returnFromWorkspace()
        assertEquals(listOf(AppKey.Home, AppKey.Workspace, AppKey.Tasks), nav.stack())
    }

    @Test
    fun shortcutOpensTasksWithANewRequestEachTime() {
        val nav = navigator(AppKey.Home)
        assertNull(nav.shortcutDelivery)
        nav.openTasks(TaskOpenRequest("task-a"))
        assertEquals(listOf(AppKey.Home, AppKey.Tasks), nav.stack())
        assertEquals(TaskShortcutDelivery(1, "task-a"), nav.shortcutDelivery)
        nav.openTasks(TaskOpenRequest())
        assertEquals(listOf(AppKey.Home, AppKey.Tasks), nav.stack())
        assertEquals(TaskShortcutDelivery(2, null), nav.shortcutDelivery)
    }

    @Test
    fun shortcutOverAWorkspaceMovesTheExistingTasksScreenUp() {
        val nav = navigator(AppKey.Home, AppKey.Tasks, AppKey.Workspace)
        nav.openTasks(TaskOpenRequest("task-a"))
        assertEquals(listOf(AppKey.Home, AppKey.Workspace, AppKey.Tasks), nav.stack())
        nav.back()
        assertEquals(AppKey.Workspace, nav.current)
    }

    @Test
    fun deliveryStaysWhileTasksIsCoveredAndGoesWithIt() {
        val nav = navigator(AppKey.Home)
        nav.openTasks(TaskOpenRequest("task-a"))
        nav.open(AppKey.Workspace)
        assertEquals(TaskShortcutDelivery(1, "task-a"), nav.shortcutDelivery)
        nav.returnFromWorkspace()
        assertEquals(TaskShortcutDelivery(1, "task-a"), nav.shortcutDelivery)
        nav.back()
        assertNull(nav.shortcutDelivery)
        // A later normal entry starts without the old request; the counter keeps counting.
        nav.open(AppKey.Tasks)
        assertNull(nav.shortcutDelivery)
        nav.openTasks(TaskOpenRequest())
        assertEquals(TaskShortcutDelivery(2, null), nav.shortcutDelivery)
    }

    @Test
    fun deliveryGoesWhenPopToRemovesTasks() {
        val nav = navigator(AppKey.Home)
        nav.openTasks(TaskOpenRequest())
        nav.popTo(AppKey.Home)
        assertNull(nav.shortcutDelivery)
    }

    @Test
    fun aFolderMovedUpIsMarkedReopenedOnce() {
        val folder = AppKey.TaskFolder(1)
        val nav = navigator(AppKey.Home)
        nav.open(folder)
        assertFalse(nav.isReopened(folder))
        nav.openTasks(TaskOpenRequest())
        nav.open(folder)
        assertEquals(listOf(AppKey.Home, AppKey.Tasks, folder), nav.stack())
        assertTrue(nav.isReopened(folder))
        assertTrue(nav.takeReopened(folder))
        assertFalse(nav.isReopened(folder))
        assertFalse(nav.takeReopened(folder))
        // Opening it again while it is on top is no reopening.
        nav.open(folder)
        assertFalse(nav.isReopened(folder))
    }

    @Test
    fun aFolderReachedWithBackIsNotReopened() {
        val folder = AppKey.TaskFolder(1)
        val nav = navigator(AppKey.Home, folder, AppKey.Tasks, AppKey.Workspace)
        nav.back()
        nav.back()
        assertEquals(folder, nav.current)
        assertFalse(nav.isReopened(folder))
        nav.open(AppKey.Workspace)
        nav.returnFromWorkspace()
        assertFalse(nav.isReopened(folder))
    }

    @Test
    fun theReopenedMarkGoesWithItsFolder() {
        val folder = AppKey.TaskFolder(1)
        val other = AppKey.TaskFolder(2)
        val nav = navigator(AppKey.Home, folder, other, AppKey.Tasks)
        nav.open(folder)
        nav.open(other)
        assertTrue(nav.isReopened(folder))
        assertTrue(nav.isReopened(other))
        nav.back()
        assertFalse(nav.isReopened(other))
        assertTrue(nav.isReopened(folder))
        nav.popTo(AppKey.Home)
        assertFalse(nav.isReopened(folder))
        // A folder opened after its old screen left starts fresh, without a stale mark.
        nav.open(folder)
        assertFalse(nav.isReopened(folder))
    }

    @Test
    fun everyKeySurvivesSavedStateRoundTrip() {
        val serializer = NavBackStackSerializer(AppKey.serializer())
        val stack = NavBackStack<AppKey>(AppKey.Home, AppKey.Tasks, AppKey.TaskFolder(42), AppKey.Settings, AppKey.Workspace)
        val restored = decodeFromSavedState(serializer, encodeToSavedState(serializer, stack))
        assertEquals(stack.toList(), restored.toList())

        val state = TaskShortcutState(3, TaskShortcutDelivery(3, "task-a"))
        assertEquals(state, decodeFromSavedState(TaskShortcutState.serializer(), encodeToSavedState(TaskShortcutState.serializer(), state)))
    }
}
