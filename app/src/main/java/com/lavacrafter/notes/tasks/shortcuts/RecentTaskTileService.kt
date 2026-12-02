// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.shortcuts

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.R
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

class RecentTaskTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    override fun onStartListening() {
        super.onStartListening()
        scope.launch {
            try {
                val container = (application as LavaNoteApplication).appContainer
                val board = recentTaskBoard(container.taskRepository.snapshot(), container.taskViewPreferences.values.first())
                qsTile?.apply {
                    label = getString(R.string.task_shortcut_title)
                    if (Build.VERSION.SDK_INT >= 29) subtitle = board.name
                    if (Build.VERSION.SDK_INT >= 34) activityLaunchForClick = taskShortcutPendingIntent(this@RecentTaskTileService)
                    state = Tile.STATE_INACTIVE
                    updateTile()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { android.util.Log.e("TaskShortcuts", "Tile update failed", error) }
        }
    }
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    override fun onClick() {
        super.onClick()
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(taskShortcutPendingIntent(this))
            return
        }
        // Below API 34 the PendingIntent overload is unavailable.
        val open = Runnable { startActivityAndCollapse(taskShortcutIntent(this)) }
        if (isLocked) unlockAndRun(open) else open.run()
    }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
