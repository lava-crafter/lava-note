// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.reminders

import com.lavacrafter.notes.tasks.domain.TaskRecord
import com.lavacrafter.notes.tasks.domain.TaskSnapshot
import com.lavacrafter.notes.tasks.domain.TaskTime
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What this device remembers between syncs. Never part of a backup. */
data class ReminderState(
    /** Reminders up to this time have been shown. Null before the first sync. */
    val shownThroughUtcMillis: Long? = null,
    val snoozes: List<SnoozedReminder> = emptyList(),
)

interface ReminderStateStore {
    fun load(): ReminderState
    fun save(state: ReminderState)
}

interface ReminderAlarm {
    /** Wakes the app for the next sync at [atUtcMillis]; null cancels the wake-up. */
    fun schedule(atUtcMillis: Long?)
}

interface ReminderNotifications {
    fun post(event: ReminderEvent, task: TaskRecord)
    /** Keys of the reminder notifications currently shown. */
    fun shownKeys(): Set<String>
    fun cancel(key: String)
}

/**
 * Shows reminders when they come and keeps one alarm for the next one.
 *
 * Instead of remembering each reminder it showed, the engine remembers the time it has shown reminders
 * through. Each sync shows the reminders after that time and up to now (at most [CATCH_UP_MILLIS] old),
 * moves the time to now and sets the alarm for the next reminder. So a reminder set for a time before
 * the last sync is never shown, a restored backup does not bring old reminders back, and a late alarm
 * still shows what it was set for. A clock moved backwards moves the time back with it.
 */
class TaskReminderEngine(
    private val snapshot: suspend () -> TaskSnapshot,
    private val appLeadMinutes: suspend () -> Int,
    private val time: TaskTime,
    private val state: ReminderStateStore,
    private val alarm: ReminderAlarm,
    private val notifications: ReminderNotifications,
) {
    companion object {
        /** After a long time off, only the reminders of the last day are shown. */
        const val CATCH_UP_MILLIS = 24 * 60 * 60 * 1000L
        const val SNOOZE_MINUTES = 10
    }

    private val lock = Mutex()

    suspend fun sync() = lock.withLock { syncLocked() }

    /** Hides the reminder [key] and shows it again in [minutes]. */
    suspend fun snooze(key: String, minutes: Int = SNOOZE_MINUTES) = lock.withLock {
        val saved = state.load()
        state.save(saved.copy(snoozes = saved.snoozes.filterNot { it.key == key } + SnoozedReminder(key, time.now() + minutes * 60_000L)))
        notifications.cancel(key)
        syncLocked()
    }

    /** Hides the reminder [key], for example after its task was completed from the notification. */
    suspend fun dismiss(key: String) = lock.withLock {
        notifications.cancel(key)
        syncLocked()
    }

    private suspend fun syncLocked() {
        val now = time.now()
        val data = snapshot()
        val saved = state.load()
        val shownThrough = saved.shownThroughUtcMillis?.coerceAtMost(now) ?: now
        val events = TaskReminderPlanner.events(data, appLeadMinutes(), saved.snoozes, time.zone())
        val from = maxOf(shownThrough, now - CATCH_UP_MILLIS)
        // Several times of one reminder (a snooze and its original) give one notification, the latest.
        events.filter { it.atUtcMillis > from && it.atUtcMillis <= now }.groupBy { it.key }.values
            .map { times -> times.maxBy { it.atUtcMillis } }
            .forEach { notifications.post(it, data.tasks.getValue(it.taskId)) }
        val pending = saved.snoozes.filter { snooze -> snooze.atUtcMillis > now && events.any { it.snoozed && it.key == snooze.key } }
        state.save(ReminderState(now, pending))
        // A notification whose reminder is gone (task completed, deleted or moved, reminder removed) goes too.
        val keys = events.mapTo(hashSetOf()) { it.key }
        notifications.shownKeys().filter { it !in keys }.forEach(notifications::cancel)
        alarm.schedule(events.firstOrNull { it.atUtcMillis > now }?.atUtcMillis)
    }
}
