// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.reminders

import com.lavacrafter.notes.tasks.domain.DueReminder
import com.lavacrafter.notes.tasks.domain.TaskRecord
import com.lavacrafter.notes.tasks.domain.TaskSnapshot
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.serialization.Serializable

enum class ReminderKind { DUE, MANUAL }

/**
 * One reminder of one task at one time. [key] names the reminder across times: a snoozed reminder
 * keeps the key of the one it was snoozed from, and its notification replaces that one's.
 */
data class ReminderEvent(
    val key: String,
    val taskId: String,
    val atUtcMillis: Long,
    val kind: ReminderKind,
    /** The user's message; blank shows the task title. Always blank for a due reminder. */
    val message: String = "",
    val snoozed: Boolean = false,
)

/** A reminder the user asked to see again later. Kept on this device only. */
@Serializable
data class SnoozedReminder(val key: String, val atUtcMillis: Long)

object TaskReminderPlanner {
    /** A task with only a date is reminded at this local time. */
    val DATE_ONLY_TIME: LocalTime = LocalTime.of(9, 0)

    fun dueKey(task: TaskRecord) = "due:${task.id}:${task.dueAtUtcMillis}"
    fun manualKey(reminderId: String) = "manual:$reminderId"

    /** When [task]'s due reminder comes, or null when it has none. [appLeadMinutes] is the app setting. */
    fun dueReminderAt(task: TaskRecord, appLeadMinutes: Int, zone: ZoneId): Long? {
        val due = task.dueAtUtcMillis ?: return null
        val lead = task.dueReminderLeadMinutes ?: appLeadMinutes
        if (lead == DueReminder.OFF || !DueReminder.isValidLead(lead)) return null
        if (!task.dueDateOnly) return due - lead * 60_000L
        // A date-only due is stored as 23:59; remind in the morning, whole days earlier for a lead of a day or more.
        val date = Instant.ofEpochMilli(due).atZone(zone).toLocalDate().minusDays((lead / (24 * 60)).toLong())
        return date.atTime(DATE_ONLY_TIME).atZone(zone).toInstant().toEpochMilli()
    }

    /**
     * Every reminder of every task that is neither in Trash nor completed, past ones included, ordered
     * by time. A snooze whose reminder no longer exists is dropped.
     */
    fun events(snapshot: TaskSnapshot, appLeadMinutes: Int, snoozes: List<SnoozedReminder>, zone: ZoneId): List<ReminderEvent> {
        fun active(task: TaskRecord?) = task != null && task.deletedAtUtcMillis == null && !snapshot.isCompleted(task.id)
        val base = buildList {
            snapshot.tasks.values.filter(::active).forEach { task ->
                dueReminderAt(task, appLeadMinutes, zone)?.let { add(ReminderEvent(dueKey(task), task.id, it, ReminderKind.DUE)) }
            }
            snapshot.reminders.values.filter { active(snapshot.tasks[it.taskId]) }.forEach {
                add(ReminderEvent(manualKey(it.id), it.taskId, it.atUtcMillis, ReminderKind.MANUAL, it.message))
            }
        }
        val byKey = base.associateBy { it.key }
        val snoozed = snoozes.mapNotNull { snooze -> byKey[snooze.key]?.copy(atUtcMillis = snooze.atUtcMillis, snoozed = true) }
        return (base + snoozed).sortedWith(compareBy({ it.atUtcMillis }, { it.key }))
    }
}
