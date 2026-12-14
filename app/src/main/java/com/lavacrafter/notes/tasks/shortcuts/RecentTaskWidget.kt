// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.shortcuts

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.content.Intent
import android.widget.RemoteViews
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.R
import com.lavacrafter.notes.app.isDark
import com.lavacrafter.notes.data.ThemeMode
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
            val mode = container.appPreferences.themeMode.first()
            val family = container.appPreferences.colorFamily.first()
            val systemIsDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val current = lavaColorScheme(mode.isDark(systemIsDark), family)
            // Following the system, API 31+ can carry both schemes and let the launcher switch them
            // with the night mode; older launchers keep the current one until the next refresh.
            val (day, night) = if (mode == ThemeMode.SYSTEM && Build.VERSION.SDK_INT >= 31) {
                lavaColorScheme(false, family) to lavaColorScheme(true, family)
            } else {
                current to current
            }
            return RemoteViews(context.packageName, R.layout.recent_task_widget).apply {
                setTextViewText(R.id.task_widget_board, board.name)
                fun color(viewId: Int, method: String, role: ColorScheme.() -> Color) {
                    if (Build.VERSION.SDK_INT >= 31) {
                        setColorInt(viewId, method, day.role().toArgb(), night.role().toArgb())
                    } else {
                        setInt(viewId, method, current.role().toArgb())
                    }
                }
                color(R.id.task_widget_board, "setTextColor") { onSurface }
                color(R.id.task_widget_label, "setTextColor") { onSurfaceVariant }
                color(R.id.task_widget_root, "setBackgroundColor") { surfaceContainer }
                color(R.id.task_widget_icon, "setColorFilter") { primary }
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
