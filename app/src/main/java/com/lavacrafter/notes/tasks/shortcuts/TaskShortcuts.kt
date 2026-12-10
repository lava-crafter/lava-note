// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.shortcuts

import android.app.Activity
import android.app.PendingIntent
import android.app.StatusBarManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.TileService
import android.util.Log
import android.widget.Toast
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.tasks.TaskViewPreferences
import com.lavacrafter.notes.tasks.domain.TaskSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*

const val OPEN_RECENT_TASK_BOARD = "com.lavacrafter.notes.OPEN_RECENT_TASK_BOARD"
const val OPEN_TASK_FROM_REMINDER = "com.lavacrafter.notes.OPEN_TASK_FROM_REMINDER"
const val EXTRA_TASK_ID = "com.lavacrafter.notes.extra.TASK_ID"

/** Opens the task board; with [taskId], also opens that task. */
data class TaskOpenRequest(val taskId: String? = null)

fun Intent.taskOpenRequestOrNull(): TaskOpenRequest? = when (action) {
    OPEN_RECENT_TASK_BOARD -> TaskOpenRequest()
    OPEN_TASK_FROM_REMINDER -> TaskOpenRequest(getStringExtra(EXTRA_TASK_ID))
    else -> null
}

/**
 * Opens [taskId] on the board. [identity] tells this intent apart from those of other notifications,
 * so each notification's pending intent keeps its own task.
 */
fun taskOpenIntent(context: Context, taskId: String, identity: String): Intent = Intent(context, MainActivity::class.java)
    .setAction(OPEN_TASK_FROM_REMINDER).putExtra(EXTRA_TASK_ID, taskId)
    .setData(android.net.Uri.fromParts("lavanote-reminder", identity, null))
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

fun recentTaskBoard(snapshot: TaskSnapshot, preferences: TaskViewPreferences) =
    snapshot.boards.getValue(preferences.selectedBoardId?.takeIf { it in snapshot.boards } ?: snapshot.roles.globalBoardId)

fun taskShortcutIntent(context: Context) = Intent(context, MainActivity::class.java)
    .setAction(OPEN_RECENT_TASK_BOARD).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

fun taskShortcutPendingIntent(context: Context): PendingIntent = PendingIntent.getActivity(context, 7008,
    taskShortcutIntent(context), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

fun requestTaskTile(activity: Activity) {
    if (Build.VERSION.SDK_INT >= 33) {
        activity.getSystemService(StatusBarManager::class.java).requestAddTileService(
            ComponentName(activity, RecentTaskTileService::class.java), activity.getString(R.string.task_shortcut_title),
            Icon.createWithResource(activity, R.drawable.ic_task_board), activity.mainExecutor) { result ->
            val message = when (result) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED, StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> R.string.task_shortcut_added
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> R.string.task_shortcut_not_added
                else -> R.string.task_shortcut_tile_manual
            }
            Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
        }
    } else Toast.makeText(activity, R.string.task_shortcut_tile_manual, Toast.LENGTH_LONG).show()
}

fun requestTaskWidget(context: Context) {
    val manager = AppWidgetManager.getInstance(context)
    if (Build.VERSION.SDK_INT >= 26 && manager.isRequestPinAppWidgetSupported) {
        manager.requestPinAppWidget(ComponentName(context, RecentTaskWidget::class.java), null, null)
    } else Toast.makeText(context, R.string.task_shortcut_widget_manual, Toast.LENGTH_LONG).show()
}

internal suspend fun observeTaskShortcuts(context: Context, container: com.lavacrafter.notes.app.AppContainer) {
    combine(container.taskRepository.observe().map { it.boards to it.roles.globalBoardId }.distinctUntilChanged(),
        container.taskViewPreferences.values.map { it.selectedBoardId }.distinctUntilChanged(),
        container.appPreferences.isDarkMode.distinctUntilChanged(), container.appPreferences.accentColor.distinctUntilChanged()
    ) { _, _, _, _ -> Unit }.collect {
        // One failed refresh must not end the observer; the next change retries it.
        try {
            RecentTaskWidget.update(context)
            TileService.requestListeningState(context, ComponentName(context, RecentTaskTileService::class.java))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { Log.e("LavaNote", "Failed to refresh task shortcuts", failure) }
    }
}
