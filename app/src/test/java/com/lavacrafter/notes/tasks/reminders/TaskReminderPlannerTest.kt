// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.reminders

import com.lavacrafter.notes.tasks.domain.*
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class TaskReminderPlannerTest {
    private val shanghai = ZoneId.of("Asia/Shanghai")
    private val base = TaskDefaults.snapshot()
    private fun at(text: String, zone: ZoneId = shanghai) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
    private fun task(id: String, due: Long? = null, dateOnly: Boolean = false, lead: Int? = null) =
        TaskRecord(id, id, 0, 0, dueAtUtcMillis = due, dueDateOnly = dateOnly, dueReminderLeadMinutes = lead)
    private fun snapshot(vararg tasks: TaskRecord, reminders: List<TaskReminder> = emptyList(), completed: Set<String> = emptySet()) =
        base.copy(tasks = tasks.associateBy { it.id }, reminders = reminders.associateBy { it.id },
            assignments = completed.map { TaskTagAssignment(it, base.roles.completedTagId) }.toSet())

    @Test fun taskLeadOverridesTheAppSettingAndOffTurnsEitherOff() {
        val due = at("2026-12-10T18:00")
        assertEquals(at("2026-12-10T17:00"), TaskReminderPlanner.dueReminderAt(task("a", due), 60, shanghai))
        assertEquals(at("2026-12-10T17:45"), TaskReminderPlanner.dueReminderAt(task("a", due, lead = 15), 60, shanghai))
        assertEquals(due, TaskReminderPlanner.dueReminderAt(task("a", due, lead = 0), DueReminder.OFF, shanghai))
        assertNull(TaskReminderPlanner.dueReminderAt(task("a", due, lead = DueReminder.OFF), 60, shanghai))
        assertNull(TaskReminderPlanner.dueReminderAt(task("a", due), DueReminder.OFF, shanghai))
        assertNull(TaskReminderPlanner.dueReminderAt(task("a"), 60, shanghai))
    }

    @Test fun dateOnlyTasksAreRemindedAtNineOnTheDayOrWholeDaysBefore() {
        val zone = shanghai
        val due = TaskTime(zone = { zone }).input(java.time.LocalDate.parse("2026-12-10"))
        assertEquals(at("2026-12-10T09:00"), TaskReminderPlanner.dueReminderAt(task("a", due, true), 0, zone))
        assertEquals(at("2026-12-10T09:00"), TaskReminderPlanner.dueReminderAt(task("a", due, true), 180, zone))
        assertEquals(at("2026-12-09T09:00"), TaskReminderPlanner.dueReminderAt(task("a", due, true), 24 * 60, zone))
        assertEquals(at("2026-12-08T09:00"), TaskReminderPlanner.dueReminderAt(task("a", due, true, lead = 2 * 24 * 60 + 30), 60, zone))
        // The due date is read in the current zone, and 9:00 is that zone's morning.
        val berlin = ZoneId.of("Europe/Berlin")
        assertEquals(at("2026-12-10T09:00", berlin), TaskReminderPlanner.dueReminderAt(task("a", due, true), 60, berlin))
    }

    @Test fun eventsSkipCompletedAndTrashedTasksAndKeepPastOnesInTimeOrder() {
        val data = snapshot(task("open", at("2026-12-10T18:00")), task("done", at("2026-12-10T18:00")),
            task("trash", at("2026-12-10T18:00")).copy(deletedAtUtcMillis = 1),
            reminders = listOf(TaskReminder("r1", "open", at("2026-12-01T08:00"), "Early"), TaskReminder("r2", "done", 1),
                TaskReminder("r3", "trash", 1)),
            completed = setOf("done"))
        val events = TaskReminderPlanner.events(data, 60, emptyList(), shanghai)
        assertEquals(listOf(
            ReminderEvent("manual:r1", "open", at("2026-12-01T08:00"), ReminderKind.MANUAL, "Early"),
            ReminderEvent("due:open:${at("2026-12-10T18:00")}", "open", at("2026-12-10T17:00"), ReminderKind.DUE),
        ), events)
    }

    @Test fun snoozesRepeatTheirReminderUnderItsKeyAndOrphanSnoozesAreDropped() {
        val data = snapshot(task("t"), reminders = listOf(TaskReminder("r", "t", 100, "Call")))
        val events = TaskReminderPlanner.events(data, 60,
            listOf(SnoozedReminder("manual:r", 700), SnoozedReminder("manual:gone", 800)), shanghai)
        assertEquals(listOf(ReminderEvent("manual:r", "t", 100, ReminderKind.MANUAL, "Call"),
            ReminderEvent("manual:r", "t", 700, ReminderKind.MANUAL, "Call", snoozed = true)), events)
    }
}
