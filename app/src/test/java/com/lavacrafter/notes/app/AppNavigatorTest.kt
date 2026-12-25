// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.serialization.NavBackStackSerializer
import androidx.savedstate.serialization.decodeFromSavedState
import androidx.savedstate.serialization.encodeToSavedState
import com.lavacrafter.notes.data.HomeLanding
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
    private fun AppNavigator.stackOf(tab: TopLevel) = stack(tab).toList()

    /** A Tasks screen that has an editor open: it keeps the pending leave until the editor closes. */
    private class EditorGuard : (() -> Unit) -> Unit {
        var pending: (() -> Unit)? = null
        var calls = 0
        override fun invoke(proceed: () -> Unit) {
            calls++
            pending = proceed
        }
    }

    @Test
    fun startsAtTheStartDestinationWithOneRootPerStack() {
        val nav = AppNavigator(TopLevel.Recent)
        assertEquals(TopLevel.Recent, nav.start)
        assertEquals(TopLevel.Recent, nav.currentTab)
        assertEquals(AppKey.Recent, nav.current)
        assertEquals(listOf(AppKey.Recent), nav.displayed)
        assertEquals(listOf(AppKey.Recent, AppKey.Home, AppKey.Tasks, AppKey.Settings), nav.allKeys)
    }

    @Test
    fun theDefaultHomeSettingPicksTheStartDestination() {
        assertEquals(TopLevel.Recent, HomeLanding.RECENT_NOTES.startTopLevel())
        assertEquals(TopLevel.Home, HomeLanding.HOME_FOLDER.startTopLevel())
        assertEquals(TopLevel.Home, HomeLanding.ALL_NOTES.startTopLevel())
    }

    @Test
    fun switchingKeepsEachStack() {
        val nav = AppNavigator(TopLevel.Home)
        nav.open(AppKey.Workspace)
        nav.selectTab(TopLevel.Tasks)
        nav.open(AppKey.TaskFolder(3))
        nav.selectTab(TopLevel.Recent)
        assertEquals(listOf(AppKey.Home, AppKey.Workspace), nav.stackOf(TopLevel.Home))
        assertEquals(listOf(AppKey.Tasks, AppKey.TaskFolder(3)), nav.stackOf(TopLevel.Tasks))
        assertEquals(listOf(AppKey.Recent), nav.stackOf(TopLevel.Recent))
        nav.selectTab(TopLevel.Tasks)
        assertEquals(AppKey.TaskFolder(3), nav.current)
    }

    @Test
    fun displayedIsTheStartStackThenTheCurrentOne() {
        val nav = AppNavigator(TopLevel.Recent)
        nav.open(AppKey.Workspace)
        assertEquals(listOf(AppKey.Recent, AppKey.Workspace), nav.displayed)
        nav.selectTab(TopLevel.Tasks)
        assertEquals(listOf(AppKey.Recent, AppKey.Workspace, AppKey.Tasks), nav.displayed)
        nav.selectTab(TopLevel.Recent)
        assertEquals(listOf(AppKey.Recent, AppKey.Workspace), nav.displayed)
    }

    @Test
    fun aNoteIsShownInHomeAtItsRootOnce() {
        val nav = AppNavigator(TopLevel.Recent)
        var dropped = 0
        nav.onWorkspaceDropped = { dropped++ }
        nav.selectTab(TopLevel.Home)
        nav.open(AppKey.Workspace)
        nav.selectTab(TopLevel.Recent)
        nav.showInHome(PlaceInHome(folderId = 4, noteId = 9))
        assertEquals(TopLevel.Home, nav.currentTab)
        assertEquals(listOf(AppKey.Home), nav.stackOf(TopLevel.Home))
        assertEquals("the notes it had open are closed", 1, dropped)
        assertEquals(PlaceInHome(4, 9), nav.takePlaceForHome())
        assertNull(nav.takePlaceForHome())
    }

    @Test
    fun backFromAnotherRootGoesToTheStartAndStaysThere() {
        val nav = AppNavigator(TopLevel.Home)
        nav.selectTab(TopLevel.Settings)
        nav.back()
        assertEquals(TopLevel.Home, nav.currentTab)
        assertEquals(listOf(AppKey.Home), nav.displayed)
        nav.back()
        assertEquals(TopLevel.Home, nav.currentTab)
        assertEquals(listOf(AppKey.Home), nav.displayed)
    }

    @Test
    fun backLeavesTheTopOfTheCurrentStackFirst() {
        val nav = AppNavigator(TopLevel.Recent)
        nav.selectTab(TopLevel.Tasks)
        nav.open(AppKey.TaskFolder(1))
        nav.open(AppKey.Workspace)
        nav.back()
        assertEquals(AppKey.TaskFolder(1), nav.current)
        nav.back()
        assertEquals(AppKey.Tasks, nav.current)
        nav.back()
        assertEquals(AppKey.Recent, nav.current)
    }

    @Test
    fun openingTheTopDestinationChangesNothing() {
        val nav = AppNavigator()
        nav.open(AppKey.Workspace)
        nav.open(AppKey.Workspace)
        assertEquals(listOf(AppKey.Home, AppKey.Workspace), nav.stackOf(TopLevel.Home))
    }

    @Test
    fun openingARootSelectsItsDestination() {
        val nav = AppNavigator()
        nav.open(AppKey.Settings)
        assertEquals(TopLevel.Settings, nav.currentTab)
        assertEquals(listOf(AppKey.Home), nav.stackOf(TopLevel.Home))
        assertEquals(listOf(AppKey.Home, AppKey.Settings), nav.displayed)
    }

    @Test
    fun openingADestinationLowerDownMovesItToTheTop() {
        val nav = AppNavigator()
        nav.open(AppKey.TaskFolder(1))
        nav.open(AppKey.Workspace)
        nav.open(AppKey.TaskFolder(1))
        assertEquals(listOf(AppKey.Home, AppKey.Workspace, AppKey.TaskFolder(1)), nav.stackOf(TopLevel.Home))
    }

    @Test
    fun openingADestinationFromAnotherStackMovesIt() {
        val nav = AppNavigator(TopLevel.Recent)
        nav.open(AppKey.Workspace)
        nav.selectTab(TopLevel.Tasks)
        nav.open(AppKey.Workspace)
        assertEquals(listOf(AppKey.Recent), nav.stackOf(TopLevel.Recent))
        assertEquals(listOf(AppKey.Tasks, AppKey.Workspace), nav.stackOf(TopLevel.Tasks))
        nav.returnFromWorkspace()
        assertEquals(AppKey.Tasks, nav.current)
    }

    @Test
    fun foldersWithDifferentIdsAreDifferentDestinations() {
        val nav = AppNavigator()
        nav.selectTab(TopLevel.Tasks)
        nav.open(AppKey.TaskFolder(1))
        nav.open(AppKey.TaskFolder(2))
        assertEquals(listOf(AppKey.Tasks, AppKey.TaskFolder(1), AppKey.TaskFolder(2)), nav.stackOf(TopLevel.Tasks))
    }

    @Test
    fun noSequenceOfOperationsLeavesADuplicateOrLosesARoot() {
        val keys = listOf(AppKey.Recent, AppKey.Home, AppKey.Tasks, AppKey.Settings, AppKey.Workspace,
            AppKey.TaskFolder(1), AppKey.TaskFolder(2))
        val nav = AppNavigator(TopLevel.Recent)
        val random = java.util.Random(24)
        repeat(1_000) {
            when (random.nextInt(7)) {
                0 -> nav.back()
                1 -> nav.popTo(keys[random.nextInt(keys.size)])
                2 -> nav.openTasks(TaskOpenRequest())
                3 -> nav.selectTab(TopLevel.entries[random.nextInt(TopLevel.entries.size)])
                4 -> nav.returnFromWorkspace()
                else -> nav.open(keys[random.nextInt(keys.size)])
            }
            assertEquals(nav.allKeys.distinct(), nav.allKeys)
            assertEquals(nav.displayed.distinct(), nav.displayed)
            TopLevel.entries.forEach { assertEquals(it.root, nav.stack(it).first()) }
            assertEquals(nav.current, nav.displayed.last())
        }
    }

    @Test
    fun selectingTheCurrentDestinationGoesBackToItsRootAndMarksIt() {
        val nav = AppNavigator()
        nav.open(AppKey.TaskFolder(4))
        nav.open(AppKey.Workspace)
        assertFalse(nav.isReselected(TopLevel.Home))
        nav.selectTab(TopLevel.Home)
        assertEquals(listOf(AppKey.Home), nav.stackOf(TopLevel.Home))
        assertTrue(nav.isReselected(TopLevel.Home))
        assertTrue(nav.takeReselected(TopLevel.Home))
        assertFalse(nav.isReselected(TopLevel.Home))
        assertFalse(nav.takeReselected(TopLevel.Home))
    }

    @Test
    fun popToLeavesEverythingAboveAnExistingDestination() {
        val nav = AppNavigator()
        nav.selectTab(TopLevel.Tasks)
        nav.open(AppKey.Workspace)
        nav.open(AppKey.TaskFolder(4))
        assertTrue(nav.popTo(AppKey.Tasks))
        assertEquals(listOf(AppKey.Tasks), nav.stackOf(TopLevel.Tasks))
        assertTrue(nav.popTo(AppKey.Tasks))
        assertFalse(nav.popTo(AppKey.Home))
        assertEquals(listOf(AppKey.Tasks), nav.stackOf(TopLevel.Tasks))
        assertEquals(TopLevel.Tasks, nav.currentTab)
    }

    @Test
    fun emptyWorkspaceReturnsToItsSource() {
        val nav = AppNavigator()
        nav.selectTab(TopLevel.Tasks)
        nav.open(AppKey.TaskFolder(5))
        nav.open(AppKey.Workspace)
        nav.returnFromWorkspace()
        assertEquals(AppKey.TaskFolder(5), nav.current)
        nav.back()
        assertEquals(AppKey.Tasks, nav.current)
    }

    @Test
    fun returnFromWorkspaceIgnoresOtherDestinations() {
        val nav = AppNavigator()
        nav.open(AppKey.Workspace)
        nav.selectTab(TopLevel.Tasks)
        nav.returnFromWorkspace()
        assertEquals(TopLevel.Tasks, nav.currentTab)
        assertEquals(listOf(AppKey.Home, AppKey.Workspace), nav.stackOf(TopLevel.Home))
    }

    @Test
    fun leavingADestinationWaitsForItsGuard() {
        val nav = AppNavigator()
        val guard = EditorGuard()
        nav.selectTab(TopLevel.Tasks)
        nav.setLeaveGuard(TopLevel.Tasks, guard)
        nav.selectTab(TopLevel.Recent)
        assertEquals(1, guard.calls)
        assertEquals(TopLevel.Tasks, nav.currentTab)
        guard.pending!!.invoke()
        assertEquals(TopLevel.Recent, nav.currentTab)
    }

    @Test
    fun aGuardThatDoesNotProceedKeepsTheDestination() {
        val nav = AppNavigator()
        nav.selectTab(TopLevel.Tasks)
        nav.setLeaveGuard(TopLevel.Tasks) { _ -> }
        nav.selectTab(TopLevel.Settings)
        nav.open(AppKey.Home)
        assertEquals(TopLevel.Tasks, nav.currentTab)
    }

    @Test
    fun theGuardDoesNotRunForBackShortcutsReselectionOrOtherDestinations() {
        val nav = AppNavigator()
        val guard = EditorGuard()
        nav.setLeaveGuard(TopLevel.Tasks, guard)
        // Going to Tasks, back, reselecting and leaving another destination are no leaving of Tasks.
        nav.selectTab(TopLevel.Tasks)
        nav.selectTab(TopLevel.Tasks)
        nav.openTasks(TaskOpenRequest())
        nav.back()
        assertEquals(TopLevel.Home, nav.currentTab)
        nav.selectTab(TopLevel.Settings)
        assertEquals(TopLevel.Settings, nav.currentTab)
        assertEquals(0, guard.calls)
    }

    @Test
    fun aGuardIsClearedOnlyByItsOwner() {
        val nav = AppNavigator()
        val old = EditorGuard()
        val new = EditorGuard()
        nav.selectTab(TopLevel.Tasks)
        nav.setLeaveGuard(TopLevel.Tasks, old)
        nav.setLeaveGuard(TopLevel.Tasks, new)
        nav.clearLeaveGuard(TopLevel.Tasks, old)
        nav.selectTab(TopLevel.Home)
        assertEquals(1, new.calls)
        nav.clearLeaveGuard(TopLevel.Tasks, new)
        nav.selectTab(TopLevel.Home)
        assertEquals(TopLevel.Home, nav.currentTab)
    }

    @Test
    fun shortcutOpensTasksFromAnyDestinationWithANewRequestEachTime() {
        val nav = AppNavigator(TopLevel.Recent)
        assertNull(nav.shortcutDelivery)
        nav.selectTab(TopLevel.Settings)
        nav.openTasks(TaskOpenRequest("task-a"))
        assertEquals(TopLevel.Tasks, nav.currentTab)
        assertEquals(TaskShortcutDelivery(1, "task-a"), nav.shortcutDelivery)
        nav.openTasks(TaskOpenRequest())
        assertEquals(listOf(AppKey.Recent, AppKey.Tasks), nav.displayed)
        assertEquals(TaskShortcutDelivery(2, null), nav.shortcutDelivery)
    }

    @Test
    fun shortcutOverAWorkspaceOfTheStartDestinationReturnsToIt() {
        val nav = AppNavigator(TopLevel.Recent)
        nav.open(AppKey.Workspace)
        nav.openTasks(TaskOpenRequest("task-a"))
        assertEquals(listOf(AppKey.Recent, AppKey.Workspace, AppKey.Tasks), nav.displayed)
        nav.back()
        assertEquals(AppKey.Workspace, nav.current)
    }

    @Test
    fun shortcutShowsTheTasksRoot() {
        val nav = AppNavigator()
        nav.selectTab(TopLevel.Tasks)
        nav.open(AppKey.TaskFolder(2))
        nav.selectTab(TopLevel.Home)
        nav.openTasks(TaskOpenRequest())
        assertEquals(listOf(AppKey.Tasks), nav.stackOf(TopLevel.Tasks))
        assertEquals(AppKey.Tasks, nav.current)
    }

    /** Without it the notes stay open with no screen that leads to them. */
    @Test
    fun aWorkspaceTakenOffTheStacksIsReported() {
        val nav = AppNavigator()
        var dropped = 0
        nav.onWorkspaceDropped = { dropped++ }
        // A shortcut while a note opened from a task shows.
        nav.selectTab(TopLevel.Tasks)
        nav.open(AppKey.Workspace)
        nav.openTasks(TaskOpenRequest())
        assertEquals(1, dropped)
        // The destination selected again with the workspace under a task folder.
        nav.open(AppKey.Workspace)
        nav.open(AppKey.TaskFolder(1))
        nav.selectTab(TopLevel.Tasks)
        assertEquals(2, dropped)
    }

    @Test
    fun aWorkspaceThatStaysOrClosesItselfIsNotReported() {
        val nav = AppNavigator()
        var dropped = 0
        nav.onWorkspaceDropped = { dropped++ }
        nav.open(AppKey.Workspace)
        nav.openTasks(TaskOpenRequest())
        // Moved to another stack, then left once its last note is closed.
        nav.open(AppKey.Workspace)
        nav.returnFromWorkspace()
        assertEquals(0, dropped)
    }

    @Test
    fun theDeliveryStaysWhileTasksIsAway() {
        val nav = AppNavigator()
        nav.openTasks(TaskOpenRequest("task-a"))
        nav.open(AppKey.Workspace)
        nav.back()
        nav.back()
        nav.selectTab(TopLevel.Tasks)
        // The Tasks screen and its view model stay for the session, so it already read this one.
        assertEquals(TaskShortcutDelivery(1, "task-a"), nav.shortcutDelivery)
    }

    @Test
    fun aFolderMovedUpIsMarkedReopenedOnce() {
        val folder = AppKey.TaskFolder(1)
        val nav = AppNavigator()
        nav.selectTab(TopLevel.Tasks)
        nav.open(folder)
        assertFalse(nav.isReopened(folder))
        nav.open(AppKey.Workspace)
        nav.open(folder)
        assertEquals(listOf(AppKey.Tasks, AppKey.Workspace, folder), nav.stackOf(TopLevel.Tasks))
        assertTrue(nav.isReopened(folder))
        assertTrue(nav.takeReopened(folder))
        assertFalse(nav.isReopened(folder))
        assertFalse(nav.takeReopened(folder))
        // Opening it again while it is on top is no reopening.
        nav.open(folder)
        assertFalse(nav.isReopened(folder))
    }

    @Test
    fun aFolderMovedFromAnotherStackIsMarkedReopened() {
        val folder = AppKey.TaskFolder(1)
        val nav = AppNavigator()
        nav.selectTab(TopLevel.Tasks)
        nav.open(folder)
        nav.selectTab(TopLevel.Home)
        nav.open(AppKey.Workspace)
        nav.open(folder)
        assertEquals(listOf(AppKey.Tasks), nav.stackOf(TopLevel.Tasks))
        assertEquals(listOf(AppKey.Home, AppKey.Workspace, folder), nav.stackOf(TopLevel.Home))
        assertTrue(nav.isReopened(folder))
    }

    @Test
    fun aFolderReachedWithBackIsNotReopened() {
        val folder = AppKey.TaskFolder(1)
        val nav = AppNavigator()
        nav.selectTab(TopLevel.Tasks)
        nav.open(folder)
        nav.open(AppKey.Workspace)
        nav.back()
        assertEquals(folder, nav.current)
        assertFalse(nav.isReopened(folder))
    }

    @Test
    fun theReopenedMarkGoesWithItsFolder() {
        val folder = AppKey.TaskFolder(1)
        val other = AppKey.TaskFolder(2)
        val nav = AppNavigator()
        nav.selectTab(TopLevel.Tasks)
        nav.open(folder)
        nav.open(other)
        nav.open(AppKey.Workspace)
        nav.open(folder)
        nav.open(other)
        assertTrue(nav.isReopened(folder))
        assertTrue(nav.isReopened(other))
        nav.back()
        assertFalse(nav.isReopened(other))
        assertTrue(nav.isReopened(folder))
        // Reselecting Tasks takes every destination above its root off the stack.
        nav.selectTab(TopLevel.Tasks)
        assertFalse(nav.isReopened(folder))
        // A folder opened after its old screen left starts fresh, without a stale mark.
        nav.open(folder)
        assertFalse(nav.isReopened(folder))
    }

    @Test
    fun theStacksAndTopLevelStateSurviveSavedStateRoundTrip() {
        val serializer = NavBackStackSerializer(AppKey.serializer())
        val stack = NavBackStack<AppKey>(AppKey.Tasks, AppKey.TaskFolder(42), AppKey.Workspace)
        assertEquals(stack.toList(), decodeFromSavedState(serializer, encodeToSavedState(serializer, stack)).toList())
        TopLevel.entries.forEach { tab ->
            val root = NavBackStack(tab.root)
            assertEquals(root.toList(), decodeFromSavedState(serializer, encodeToSavedState(serializer, root)).toList())
        }

        val topLevel = TopLevelState(TopLevel.Recent, TopLevel.Settings)
        assertEquals(topLevel, decodeFromSavedState(TopLevelState.serializer(), encodeToSavedState(TopLevelState.serializer(), topLevel)))

        val state = TaskShortcutState(3, TaskShortcutDelivery(3, "task-a"))
        assertEquals(state, decodeFromSavedState(TaskShortcutState.serializer(), encodeToSavedState(TaskShortcutState.serializer(), state)))
    }
}
