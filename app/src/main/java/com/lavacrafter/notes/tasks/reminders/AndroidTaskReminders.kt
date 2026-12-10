// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.reminders

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
import com.lavacrafter.notes.tasks.shortcuts.EXTRA_TASK_ID
import com.lavacrafter.notes.tasks.shortcuts.taskOpenIntent
import com.lavacrafter.notes.R
import com.lavacrafter.notes.tasks.domain.TaskRecord
import com.lavacrafter.notes.tasks.domain.TaskTime
import java.time.Instant
import java.time.format.DateTimeFormatter
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private const val TAG = "TaskReminders"

/** Device-local reminder state in its own SharedPreferences file. */
internal class SharedPreferencesReminderState(context: Context) : ReminderStateStore {
    private val prefs = context.applicationContext.getSharedPreferences("task_reminders", Context.MODE_PRIVATE)
    private val snoozeList = ListSerializer(SnoozedReminder.serializer())

    override fun load() = ReminderState(
        shownThroughUtcMillis = if (prefs.contains(SHOWN_THROUGH)) prefs.getLong(SHOWN_THROUGH, 0L) else null,
        // Unreadable snoozes are dropped rather than stopping every reminder.
        snoozes = prefs.getString(SNOOZES, null)?.let { runCatching { Json.decodeFromString(snoozeList, it) }.getOrNull() }.orEmpty(),
    )

    override fun save(state: ReminderState) {
        // Written before returning: a receiver's process may be stopped right after its work ends,
        // and a lost watermark would show the last day's reminders again.
        prefs.edit(commit = true) {
            state.shownThroughUtcMillis?.let { putLong(SHOWN_THROUGH, it) } ?: remove(SHOWN_THROUGH)
            putString(SNOOZES, Json.encodeToString(snoozeList, state.snoozes))
        }
    }

    private companion object {
        const val SHOWN_THROUGH = "shown_through_utc_millis"
        const val SNOOZES = "snoozes"
    }
}

/** True when the app may set exact alarms; below Android 12 it always may. */
fun canScheduleExactReminders(context: Context): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
    context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

/** One alarm that wakes [TaskReminderReceiver]; exact when the user allows it, otherwise inexact. */
internal class AlarmManagerReminderAlarm(context: Context) : ReminderAlarm {
    private val context = context.applicationContext

    override fun schedule(atUtcMillis: Long?) {
        val manager = context.getSystemService(AlarmManager::class.java)
        val intent = PendingIntent.getBroadcast(context, REQUEST_CODE,
            Intent(context, TaskReminderReceiver::class.java).setAction(TaskReminderReceiver.ACTION_FIRE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        if (atUtcMillis == null) { manager.cancel(intent); return }
        if (canScheduleExactReminders(context)) {
            try {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atUtcMillis, intent)
                return
            } catch (revoked: SecurityException) {
                Log.w(TAG, "Exact alarm refused; using an inexact one", revoked)
            }
        }
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atUtcMillis, intent)
    }

    private companion object { const val REQUEST_CODE = 7101 }
}

/** Reminder notifications: one per reminder, tagged with its key, in a due channel and a reminder channel. */
internal class SystemReminderNotifications(context: Context, private val time: TaskTime) : ReminderNotifications {
    private val context = context.applicationContext
    private val manager = NotificationManagerCompat.from(this.context)

    companion object {
        const val DUE_CHANNEL = "task_due_reminders"
        const val MANUAL_CHANNEL = "task_reminders"
        const val NOTIFICATION_ID = 7101
        private const val TAG_PREFIX = "task-reminder:"
        private val DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd")
        private val DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    }

    /** Creates the channels, or renames them after a language change. */
    fun ensureChannels() {
        manager.createNotificationChannelsCompat(listOf(
            NotificationChannelCompat.Builder(DUE_CHANNEL, NotificationManagerCompat.IMPORTANCE_HIGH)
                .setName(context.getString(R.string.task_reminder_channel_due))
                .setDescription(context.getString(R.string.task_reminder_channel_due_description)).build(),
            NotificationChannelCompat.Builder(MANUAL_CHANNEL, NotificationManagerCompat.IMPORTANCE_HIGH)
                .setName(context.getString(R.string.task_reminder_channel_manual))
                .setDescription(context.getString(R.string.task_reminder_channel_manual_description)).build(),
        ))
    }

    private fun dueText(task: TaskRecord): String? = task.dueAtUtcMillis?.let {
        context.getString(R.string.task_reminder_notification_due,
            Instant.ofEpochMilli(it).atZone(time.zone()).format(if (task.dueDateOnly) DATE else DATE_TIME))
    }

    @SuppressLint("MissingPermission") // Checked through areNotificationsEnabled, which covers the runtime permission.
    override fun post(event: ReminderEvent, task: TaskRecord) {
        if (!manager.areNotificationsEnabled()) { Log.i(TAG, "Notifications are off; reminder ${event.key} not shown"); return }
        ensureChannels()
        val custom = event.message.isNotBlank()
        val title = if (custom) event.message else task.title
        val text = when {
            event.kind == ReminderKind.DUE -> dueText(task)
            custom -> listOfNotNull(task.title, dueText(task)).joinToString(" · ")
            else -> dueText(task) ?: context.getString(R.string.task_reminder_notification_reminder)
        }
        val open = PendingIntent.getActivity(context, 0, taskOpenIntent(context, task.id, event.key),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        fun button(action: String) = PendingIntent.getBroadcast(context, 0, Intent(context, TaskReminderReceiver::class.java)
            .setAction(action).setData(android.net.Uri.fromParts("lavanote-reminder", event.key, null))
            .putExtra(TaskReminderReceiver.EXTRA_KEY, event.key).putExtra(EXTRA_TASK_ID, task.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, if (event.kind == ReminderKind.DUE) DUE_CHANNEL else MANUAL_CHANNEL)
            .setSmallIcon(R.drawable.ic_task_board)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setWhen(event.atUtcMillis).setShowWhen(true)
            .setContentIntent(open)
            .addAction(R.drawable.ic_task_board, context.getString(R.string.task_reminder_action_complete), button(TaskReminderReceiver.ACTION_COMPLETE))
            .addAction(R.drawable.ic_task_board, context.resources.getQuantityString(R.plurals.task_reminder_action_snooze,
                TaskReminderEngine.SNOOZE_MINUTES, TaskReminderEngine.SNOOZE_MINUTES), button(TaskReminderReceiver.ACTION_SNOOZE))
            .setAutoCancel(true)
            .build()
        try { manager.notify(TAG_PREFIX + event.key, NOTIFICATION_ID, notification) }
        catch (denied: SecurityException) { Log.w(TAG, "Reminder ${event.key} not shown", denied) }
    }

    override fun shownKeys(): Set<String> = context.getSystemService(NotificationManager::class.java).activeNotifications
        .filter { it.id == NOTIFICATION_ID && it.tag?.startsWith(TAG_PREFIX) == true }
        .mapTo(hashSetOf()) { it.tag.removePrefix(TAG_PREFIX) }

    override fun cancel(key: String) = manager.cancel(TAG_PREFIX + key, NOTIFICATION_ID)
}
