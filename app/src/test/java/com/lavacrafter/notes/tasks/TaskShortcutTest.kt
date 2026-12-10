// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.lavacrafter.notes.references.TargetResolvers
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.shortcuts.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implements
import org.robolectric.annotation.Implementation
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24])
class TaskShortcutTest {
    @Implements(android.service.quicksettings.TileService::class)
    class TilePlatform : org.robolectric.shadows.ShadowService() {
        var locked = false
        var unlockRequested = false
        var intent: android.content.Intent? = null
        var pending: android.app.PendingIntent? = null
        @Implementation fun isLocked() = locked
        @Implementation fun unlockAndRun(action: Runnable) { unlockRequested = true; action.run() }
        @Implementation fun startActivityAndCollapse(value: android.content.Intent) { intent = value }
        @Implementation(minSdk = 34) fun startActivityAndCollapse(value: android.app.PendingIntent) { pending = value }
    }
    private class Store : TaskStore {
        val data = MutableStateFlow(TaskDefaults.snapshot())
        override suspend fun snapshot() = data.value
        override fun observe() = data
        override suspend fun <T> transaction(block: suspend (TaskSnapshot) -> Pair<TaskSnapshot, T>): T {
            val (next, result) = block(data.value); data.value = next; return result
        }
    }
    private class Preferences : TaskViewPreferenceStore {
        override val values = MutableStateFlow(TaskViewPreferences())
        override suspend fun selectBoard(boardId: String) { values.value = values.value.copy(selectedBoardId = boardId) }
        override suspend fun setView(boardId: String, value: TaskViewPreference) { values.value = values.value.copy(boards = values.value.boards + (boardId to value)) }
    }
    private fun settle() { repeat(8) { shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS) } }
    @Test fun requestReadsLatestBoardAndPreservesSortButClearsFiltersAndGroupedMode() = runBlocking {
        val repo = TaskRepository(Store(), targets = TargetResolvers(emptyList()))
        val prefs = Preferences()
        val vm = TasksViewModel(repo, prefs, SavedStateHandle())
        val owner = ViewModelStore().also { it.put("tasks", vm) }
        try {
            withTimeout(5000) { while (vm.state.value.loading) { settle(); delay(1) } }
            val board = repo.createBoard("Latest", TaskScopes.tags("status")); repo.setSort(board, TaskSort.DUE)
            prefs.selectBoard(board); prefs.setView(board, TaskViewPreference(TaskViewMode.GROUPED, "status"))
            vm.setSearch("filter"); vm.setRequiredTags(setOf("category-1")); vm.setCompleted(true); vm.newTask()
            vm.openRecentBoard(1)
            assertEquals(TaskBrowserSession(boardId = board), vm.state.value.session)
            assertEquals(TaskSort.DUE, vm.state.value.board!!.sort)
            assertEquals(TaskViewMode.BOARD, vm.state.value.view.mode)
            vm.setSearch("new filter"); vm.openRecentBoard(1)
            assertEquals("new filter", vm.state.value.session.search)
            repo.deleteBoard(board); vm.openRecentBoard(2)
            assertEquals("global", vm.state.value.session.boardId)
        } finally { owner.clear() }
    }
    @Test fun noHistoryAndDeletedHistoryFallBackToGlobalAndRenamesResolveFresh() {
        val snapshot = TaskDefaults.snapshot()
        assertEquals("global", recentTaskBoard(snapshot, TaskViewPreferences()).id)
        assertEquals("global", recentTaskBoard(snapshot, TaskViewPreferences("deleted")).id)
        val renamed = snapshot.copy(boards = snapshot.boards + ("global" to snapshot.boards.getValue("global").copy(name = "Renamed")))
        assertEquals("Renamed", recentTaskBoard(renamed, TaskViewPreferences("global")).name)
    }
    @Test fun returningToAnExistingBrowserMarksItsBoardAsMostRecentlyUsed() = runBlocking {
        val repo = TaskRepository(Store(), targets = TargetResolvers(emptyList()))
        val board = repo.createBoard("Restored", TaskScopes.tags("status"))
        val prefs = Preferences()
        val vm = TasksViewModel(repo, prefs)
        val owner = ViewModelStore().also { it.put("tasks", vm) }
        try {
            withTimeout(5000) { while (vm.state.value.loading) { settle(); delay(1) } }
            vm.selectBoard(board); settle()
            prefs.selectBoard("global"); settle()
            assertEquals(board, vm.state.value.session.boardId)
            vm.markBoardVisited(); settle()
            assertEquals(board, prefs.values.value.selectedBoardId)
        } finally { owner.clear() }
    }
    @Test @Config(sdk = [24, 26, 33, 34, 35]) fun platformEntriesAreExplicitImmutableAndProtectedAcrossApiBranches() {
        val context = RuntimeEnvironment.getApplication()
        val intent = taskShortcutIntent(context)
        assertEquals(OPEN_RECENT_TASK_BOARD, intent.action)
        assertEquals("com.lavacrafter.notes.MainActivity", intent.component!!.className)
        assertNull(intent.extras)
        val pending = taskShortcutPendingIntent(context)
        assertEquals(OPEN_RECENT_TASK_BOARD, shadowOf(pending).savedIntent.action)
        assertTrue(shadowOf(pending).flags and android.app.PendingIntent.FLAG_IMMUTABLE != 0)
        val service = context.packageManager.getServiceInfo(ComponentName(context, RecentTaskTileService::class.java), PackageManager.GET_META_DATA)
        assertTrue(service.exported)
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", service.permission)
        val receiver = context.packageManager.getReceiverInfo(ComponentName(context, RecentTaskWidget::class.java), PackageManager.GET_META_DATA)
        assertFalse(receiver.exported)
        assertTrue(receiver.metaData.getInt("android.appwidget.provider") != 0)
    }
    @Test @Config(sdk = [24, 33, 34, 35], shadows = [TilePlatform::class]) fun tileWaitsForUnlockAndUsesTheSupportedLaunchOverload() {
        val service = org.robolectric.Robolectric.buildService(RecentTaskTileService::class.java).create().get()
        val platform = org.robolectric.shadow.api.Shadow.extract<TilePlatform>(service)
        try {
            platform.locked = true
            service.onClick()
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                assertFalse(platform.unlockRequested)
                assertNotNull(platform.pending); assertNull(platform.intent)
                assertEquals(OPEN_RECENT_TASK_BOARD, shadowOf(platform.pending!!).savedIntent.action)
            } else {
                assertTrue(platform.unlockRequested)
                assertNotNull(platform.intent); assertNull(platform.pending)
                assertEquals(OPEN_RECENT_TASK_BOARD, platform.intent!!.action)
            }
        } finally { service.onDestroy() }
    }
    @Test @Config(sdk = [24, 26]) fun unsupportedPinAndOlderTileAdditionExplainTheManualPath() {
        val context = RuntimeEnvironment.getApplication()
        if (android.os.Build.VERSION.SDK_INT >= 26) shadowOf(android.appwidget.AppWidgetManager.getInstance(context)).setRequestPinAppWidgetSupported(false)
        requestTaskWidget(context)
        assertEquals(context.getString(com.lavacrafter.notes.R.string.task_shortcut_widget_manual), org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        requestTaskTile(activity)
        assertEquals(context.getString(com.lavacrafter.notes.R.string.task_shortcut_tile_manual), org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
        activity.finish()
    }
    @Test fun reminderRequestOpensTheTaskOnTheRecentBoardOrTheGlobalOneAndReportsAMissingTask() = runBlocking {
        val repo = TaskRepository(Store(), targets = TargetResolvers(emptyList()))
        val prefs = Preferences()
        val vm = TasksViewModel(repo, prefs, SavedStateHandle())
        val owner = ViewModelStore().also { it.put("tasks", vm) }
        try {
            withTimeout(5000) { while (vm.state.value.loading) { settle(); delay(1) } }
            val board = repo.createBoard("Recent", TaskScopes.tags("status"))
            val onBoard = repo.create(NewTask("On board"), board)
            val elsewhere = repo.create(NewTask("Elsewhere"))
            val trashed = repo.create(NewTask("Trashed")).also { repo.delete(setOf(it)) }
            prefs.selectBoard(board)
            vm.setSearch("hides it")
            assertTrue(vm.openRecentBoard(1, onBoard))
            assertEquals(board, vm.state.value.session.boardId)
            assertEquals("", vm.state.value.session.search)
            assertEquals(onBoard, vm.state.value.session.editor!!.taskId)
            assertEquals(board, vm.state.value.session.editor!!.boardId)
            // The same request again (a recreated route) changes nothing.
            vm.closeEditor()
            assertTrue(vm.openRecentBoard(1, onBoard))
            assertNull(vm.state.value.session.editor)
            assertTrue(vm.openRecentBoard(2, elsewhere))
            assertEquals("global", vm.state.value.session.boardId)
            assertEquals(elsewhere, vm.state.value.session.editor!!.taskId)
            assertFalse(vm.openRecentBoard(3, trashed))
            assertNull(vm.state.value.session.editor)
            assertFalse(vm.openRecentBoard(4, "missing"))
            assertNull(vm.state.value.session.editor)
            assertTrue(vm.openRecentBoard(5))
            assertNull(vm.state.value.session.editor)
        } finally { owner.clear() }
    }
    @Test fun intentsNameTheBoardOrTheTaskAndOthersAreIgnored() {
        val context = RuntimeEnvironment.getApplication()
        assertEquals(TaskOpenRequest(), taskShortcutIntent(context).taskOpenRequestOrNull())
        val open = taskOpenIntent(context, "task-1", "manual:r")
        assertEquals(TaskOpenRequest("task-1"), open.taskOpenRequestOrNull())
        assertEquals("com.lavacrafter.notes.MainActivity", open.component!!.className)
        assertNull(android.content.Intent(android.content.Intent.ACTION_MAIN).taskOpenRequestOrNull())
        // Each notification keeps its own pending intent, and with it its own task.
        val first = android.app.PendingIntent.getActivity(context, 0, open, android.app.PendingIntent.FLAG_IMMUTABLE)
        val second = android.app.PendingIntent.getActivity(context, 0, taskOpenIntent(context, "task-2", "manual:s"), android.app.PendingIntent.FLAG_IMMUTABLE)
        assertNotEquals(first, second)
        assertEquals("task-2", shadowOf(second).savedIntent.getStringExtra(EXTRA_TASK_ID))
    }
}
