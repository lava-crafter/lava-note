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
                    state = Tile.STATE_INACTIVE
                    updateTile()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { android.util.Log.e("TaskShortcuts", "Tile update failed", error) }
        }
    }
    @Suppress("DEPRECATION")
    override fun onClick() {
        super.onClick()
        android.util.Log.i("TaskShortcutProbe", "[DEBUG-phase8] tile click locked=$isLocked")
        val open = Runnable {
            android.util.Log.i("TaskShortcutProbe", "[DEBUG-phase8] unlock callback launching")
            if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(taskShortcutPendingIntent(this))
            else startActivityAndCollapse(taskShortcutIntent(this))
        }
        if (isLocked) unlockAndRun(open) else open.run()
    }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
