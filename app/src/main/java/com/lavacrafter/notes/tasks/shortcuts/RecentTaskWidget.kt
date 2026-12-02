// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.shortcuts

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.R
import com.lavacrafter.notes.ui.design.lavaColorScheme
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class RecentTaskWidget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == AppWidgetManager.ACTION_APPWIDGET_UPDATE || intent.action == AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED) {
            val pending = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try { update(context) }
                catch (error: Exception) { android.util.Log.e("TaskShortcuts", "Widget update failed", error) }
                finally { pending.finish() }
            }
        }
    }
    companion object {
        private val updates = Mutex()
        suspend fun views(context: Context): RemoteViews {
            val container = (context.applicationContext as LavaNoteApplication).appContainer
            val board = recentTaskBoard(container.taskRepository.snapshot(), container.taskViewPreferences.values.first())
            val colors = lavaColorScheme(container.appPreferences.isDarkMode.first(), container.appPreferences.accentColor.first())
            return RemoteViews(context.packageName, R.layout.recent_task_widget).apply {
                setTextViewText(R.id.task_widget_board, board.name)
                setTextColor(R.id.task_widget_board, colors.onSurface.toArgb())
                setTextColor(R.id.task_widget_label, colors.onSurfaceVariant.toArgb())
                setInt(R.id.task_widget_root, "setBackgroundColor", colors.surfaceContainer.toArgb())
                setInt(R.id.task_widget_icon, "setColorFilter", colors.primary.toArgb())
                setOnClickPendingIntent(R.id.task_widget_root, taskShortcutPendingIntent(context))
            }
        }
        suspend fun update(context: Context) = updates.withLock {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, RecentTaskWidget::class.java))
            if (ids.isNotEmpty()) manager.updateAppWidget(ids, views(context))
        }
    }
}
