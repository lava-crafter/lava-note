// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.reminders

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.lavacrafter.notes.LavaNoteApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private fun BroadcastReceiver.inBackground(context: Context, reason: String?, block: suspend (com.lavacrafter.notes.app.AppContainer) -> Unit) {
    val pending = goAsync()
    CoroutineScope(Dispatchers.IO).launch {
        try { block((context.applicationContext as LavaNoteApplication).appContainer) }
        catch (error: Exception) { Log.e("TaskReminders", "Reminder work failed after $reason", error) }
        finally { pending.finish() }
    }
}

private fun BroadcastReceiver.syncReminders(context: Context, reason: String?) = inBackground(context, reason) { it.taskReminders.sync() }

/** The app's own reminder alarm and the buttons on reminder notifications. Not exported. */
class TaskReminderReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_FIRE = "com.lavacrafter.notes.action.TASK_REMINDER_FIRE"
        const val ACTION_COMPLETE = "com.lavacrafter.notes.action.TASK_REMINDER_COMPLETE"
        const val ACTION_SNOOZE = "com.lavacrafter.notes.action.TASK_REMINDER_SNOOZE"
        const val EXTRA_KEY = "com.lavacrafter.notes.extra.REMINDER_KEY"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val key = intent.getStringExtra(EXTRA_KEY)
        when (intent.action) {
            ACTION_FIRE -> syncReminders(context, intent.action)
            ACTION_COMPLETE -> if (key != null) inBackground(context, intent.action) { container ->
                val taskId = intent.getStringExtra(com.lavacrafter.notes.tasks.shortcuts.EXTRA_TASK_ID)
                // A task deleted since the notification was shown cannot be completed; the notification goes either way.
                try { taskId?.let { container.taskRepository.complete(it) } }
                catch (refused: IllegalArgumentException) { Log.i("TaskReminders", "Task of reminder $key not completed", refused) }
                catch (refused: IllegalStateException) { Log.i("TaskReminders", "Task of reminder $key not completed", refused) }
                container.taskReminders.dismiss(key)
            }
            ACTION_SNOOZE -> if (key != null) inBackground(context, intent.action) { it.taskReminders.snooze(key) }
        }
    }
}

/** System events after which the alarm must be set again or reminder times have moved. */
class TaskReminderSystemReceiver : BroadcastReceiver() {
    // Only compared with the received action: older versions never send the exact-alarm one.
    @SuppressLint("InlinedApi")
    private val actions = setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED,
        Intent.ACTION_TIMEZONE_CHANGED, AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action in actions) syncReminders(context, intent.action)
    }
}
