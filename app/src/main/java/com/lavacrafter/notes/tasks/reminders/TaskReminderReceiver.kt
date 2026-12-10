// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.reminders

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.lavacrafter.notes.LavaNoteApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private fun BroadcastReceiver.syncReminders(context: Context, reason: String?) {
    val pending = goAsync()
    CoroutineScope(Dispatchers.IO).launch {
        try { (context.applicationContext as LavaNoteApplication).appContainer.taskReminders.sync() }
        catch (error: Exception) { Log.e("TaskReminders", "Reminder sync failed after $reason", error) }
        finally { pending.finish() }
    }
}

/** The app's own reminder alarm. Not exported. */
class TaskReminderReceiver : BroadcastReceiver() {
    companion object { const val ACTION_FIRE = "com.lavacrafter.notes.action.TASK_REMINDER_FIRE" }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_FIRE) syncReminders(context, intent.action)
    }
}

/** System events after which the alarm must be set again or reminder times have moved. */
class TaskReminderSystemReceiver : BroadcastReceiver() {
    private val actions = setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED,
        Intent.ACTION_TIMEZONE_CHANGED, AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action in actions) syncReminders(context, intent.action)
    }
}
