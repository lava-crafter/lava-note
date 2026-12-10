// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.reminders

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import com.lavacrafter.notes.R
import com.lavacrafter.notes.tasks.domain.TaskRecord
import com.lavacrafter.notes.tasks.domain.TaskTime
import com.lavacrafter.notes.tasks.editor.EditorReminder
import com.lavacrafter.notes.tasks.editor.TaskEditValues
import com.lavacrafter.notes.tasks.editor.ui.setsReminder
import java.time.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidTaskRemindersTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val zone = ZoneId.of("Asia/Shanghai")
    private val time = TaskTime(Clock.systemUTC()) { zone }
    private val notifications = SystemReminderNotifications(context, time)
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val due = LocalDateTime.parse("2026-12-10T18:00").atZone(zone).toInstant().toEpochMilli()
    private val task = TaskRecord("t", "Pay rent", 0, 0, dueAtUtcMillis = due)

    private fun shown(key: String): Notification = shadowOf(manager).getNotification("task-reminder:$key", SystemReminderNotifications.NOTIFICATION_ID)

    @Test fun dueAndManualRemindersUseTheirChannelsAndTexts() {
        notifications.post(ReminderEvent("due:t:$due", "t", due - 3_600_000, ReminderKind.DUE), task)
        notifications.post(ReminderEvent("manual:a", "t", 1, ReminderKind.MANUAL, "Transfer today"), task)
        notifications.post(ReminderEvent("manual:b", "t", 2, ReminderKind.MANUAL), task.copy(dueAtUtcMillis = null))
        val dueText = context.getString(R.string.task_reminder_notification_due, "2026-12-10 18:00")
        shown("due:t:$due").let {
            assertEquals(SystemReminderNotifications.DUE_CHANNEL, it.channelId)
            assertEquals("Pay rent", it.extras.getString(Notification.EXTRA_TITLE))
            assertEquals(dueText, it.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            assertNotNull(it.contentIntent)
        }
        shown("manual:a").let {
            assertEquals(SystemReminderNotifications.MANUAL_CHANNEL, it.channelId)
            assertEquals("Transfer today", it.extras.getString(Notification.EXTRA_TITLE))
            assertEquals("Pay rent · $dueText", it.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        }
        shown("manual:b").let {
            assertEquals("Pay rent", it.extras.getString(Notification.EXTRA_TITLE))
            assertEquals(context.getString(R.string.task_reminder_notification_reminder), it.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        }
        assertEquals(setOf(SystemReminderNotifications.DUE_CHANNEL, SystemReminderNotifications.MANUAL_CHANNEL),
            manager.notificationChannels.map { it.id }.toSet())
        assertEquals(setOf("due:t:$due", "manual:a", "manual:b"), notifications.shownKeys())
        notifications.cancel("manual:a")
        assertEquals(setOf("due:t:$due", "manual:b"), notifications.shownKeys())
    }

    @Test fun nothingIsPostedWhileNotificationsAreOff() {
        shadowOf(manager).setNotificationsEnabled(false)
        notifications.post(ReminderEvent("manual:a", "t", 1, ReminderKind.MANUAL), task)
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }

    @Test fun alarmIsExactOnlyWhenAllowedAndCanBeCancelled() {
        val alarms = shadowOf(context.getSystemService(AlarmManager::class.java))
        val alarm = AlarmManagerReminderAlarm(context)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        alarm.schedule(5_000)
        assertEquals(5_000L, alarms.peekNextScheduledAlarm()!!.triggerAtMs)
        assertTrue(alarms.peekNextScheduledAlarm()!!.isAllowWhileIdle)
        assertEquals(1, alarms.scheduledAlarms.size)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        alarm.schedule(9_000) // Replaces the earlier alarm.
        assertEquals(1, alarms.scheduledAlarms.size)
        assertEquals(9_000L, alarms.peekNextScheduledAlarm()!!.triggerAtMs)
        alarm.schedule(null)
        assertTrue(alarms.scheduledAlarms.isEmpty())
    }

    @Test fun stateSurvivesAndUnreadableSnoozesAreDropped() {
        val store = SharedPreferencesReminderState(context)
        assertEquals(ReminderState(), store.load())
        store.save(ReminderState(42, listOf(SnoozedReminder("manual:a", 99))))
        assertEquals(ReminderState(42, listOf(SnoozedReminder("manual:a", 99))), SharedPreferencesReminderState(context).load())
        context.getSharedPreferences("task_reminders", Context.MODE_PRIVATE).edit().putString("snoozes", "{broken").commit()
        assertEquals(ReminderState(42), store.load())
    }

    @Test fun onlyAddingAReminderOrTurningTheDueReminderOnAsksForNotifications() {
        val before = TaskEditValues(title = "T", reminders = listOf(EditorReminder("a", 1)))
        assertTrue(setsReminder(before, before.copy(reminders = before.reminders + EditorReminder("b", 2))))
        assertFalse(setsReminder(before, before.copy(reminders = listOf(EditorReminder("a", 5, "moved")))))
        assertFalse(setsReminder(before, before.copy(reminders = emptyList())))
        assertTrue(setsReminder(before, before.copy(dueReminderLeadMinutes = 15)))
        assertFalse(setsReminder(before, before.copy(dueReminderLeadMinutes = -1)))
        assertFalse(setsReminder(before, before.copy(title = "Other")))
    }

    @Test fun notificationOpensItsTaskAndOffersDoneAndSnooze() {
        notifications.post(ReminderEvent("manual:a", "t", 1, ReminderKind.MANUAL), task)
        val notification = shown("manual:a")
        val open = shadowOf(notification.contentIntent).savedIntent
        assertEquals(com.lavacrafter.notes.tasks.shortcuts.OPEN_TASK_FROM_REMINDER, open.action)
        assertEquals("t", open.getStringExtra(com.lavacrafter.notes.tasks.shortcuts.EXTRA_TASK_ID))
        assertTrue(shadowOf(notification.contentIntent).isImmutable)
        assertEquals(listOf(context.getString(R.string.task_reminder_action_complete),
            context.resources.getQuantityString(R.plurals.task_reminder_action_snooze, 10, 10)), notification.actions.map { it.title.toString() })
        val (complete, snooze) = notification.actions.map { shadowOf(it.actionIntent).savedIntent }
        assertEquals(TaskReminderReceiver.ACTION_COMPLETE, complete.action)
        assertEquals("manual:a", complete.getStringExtra(TaskReminderReceiver.EXTRA_KEY))
        assertEquals("t", complete.getStringExtra(com.lavacrafter.notes.tasks.shortcuts.EXTRA_TASK_ID))
        assertEquals(TaskReminderReceiver::class.java.name, complete.component!!.className)
        assertEquals(TaskReminderReceiver.ACTION_SNOOZE, snooze.action)
        assertTrue(notification.actions.all { shadowOf(it.actionIntent).isImmutable })
    }

    @Test fun onlyTheSystemEventReceiverIsExported() {
        val packages = context.packageManager
        assertFalse(packages.getReceiverInfo(android.content.ComponentName(context, TaskReminderReceiver::class.java), 0).exported)
        assertTrue(packages.getReceiverInfo(android.content.ComponentName(context, TaskReminderSystemReceiver::class.java), 0).exported)
    }
}
