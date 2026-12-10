// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.reminders

import com.lavacrafter.notes.tasks.domain.*
import java.time.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TaskReminderEngineTest {
    private val minute = 60_000L
    private var now = Instant.parse("2026-12-09T06:00:00Z").toEpochMilli()
    private val clock = object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant(): Instant = Instant.ofEpochMilli(now)
    }
    private var data = TaskDefaults.snapshot()
    private var appLead = 60
    private var saved = ReminderState()
    private val posted = mutableListOf<ReminderEvent>()
    private val shown = linkedSetOf<String>()
    private val alarms = mutableListOf<Long?>()
    private val engine = TaskReminderEngine(
        snapshot = { data }, appLeadMinutes = { appLead }, time = TaskTime(clock) { ZoneOffset.UTC },
        state = object : ReminderStateStore {
            override fun load() = saved
            override fun save(state: ReminderState) { saved = state }
        },
        alarm = object : ReminderAlarm { override fun schedule(atUtcMillis: Long?) { alarms += atUtcMillis } },
        notifications = object : ReminderNotifications {
            override fun post(event: ReminderEvent, task: TaskRecord) { posted += event; shown += event.key }
            override fun shownKeys() = shown.toSet()
            override fun cancel(key: String) { shown -= key }
        },
    )
    private fun addTask(id: String, due: Long? = null, completed: Boolean = false) {
        data = data.copy(tasks = data.tasks + (id to TaskRecord(id, id, 0, 0, dueAtUtcMillis = due)),
            assignments = data.assignments + listOfNotNull(TaskTagAssignment(id, data.roles.completedTagId).takeIf { completed }))
    }
    private fun remind(id: String, taskId: String, at: Long) { data = data.copy(reminders = data.reminders + (id to TaskReminder(id, taskId, at))) }
    private fun sync() = runBlocking { engine.sync() }

    @Test fun firstSyncShowsNothingOldAndSetsTheAlarmForTheNextReminder() {
        addTask("t", due = now + 3 * 60 * minute)
        remind("past", "t", now - minute)
        sync()
        assertTrue(posted.isEmpty())
        assertEquals(now, saved.shownThroughUtcMillis)
        assertEquals(now + 2 * 60 * minute, alarms.last()) // Due in three hours, reminded an hour before.
    }

    @Test fun eachReminderIsShownOnceWhenItsTimeComesEvenIfTheAlarmIsLate() {
        addTask("t")
        remind("r", "t", now + 10 * minute)
        sync()
        now += 17 * minute // An inexact alarm came seven minutes late.
        sync()
        assertEquals(listOf("manual:r"), posted.map { it.key })
        now += minute
        sync()
        assertEquals(1, posted.size)
        assertNull(alarms.last())
    }

    @Test fun aReminderSetForATimeBeforeTheLastSyncIsNotShown() {
        addTask("t")
        sync()
        now += 10 * minute
        remind("late", "t", now - 20 * minute)
        sync()
        assertTrue(posted.isEmpty())
    }

    @Test fun afterALongTimeOffOnlyTheLastDayIsShown() {
        addTask("t")
        sync()
        remind("old", "t", now + 60 * minute)
        remind("recent", "t", now + 3 * 24 * 60 * minute)
        now += 3 * 24 * 60 * minute + 30 * minute
        sync()
        assertEquals(listOf("manual:recent"), posted.map { it.key })
    }

    @Test fun aClockMovedBackwardsMovesTheShownTimeBack() {
        addTask("t")
        sync()
        now -= 60 * minute
        remind("r", "t", now + 5 * minute)
        sync()
        assertEquals(now, saved.shownThroughUtcMillis)
        now += 5 * minute
        sync()
        assertEquals(listOf("manual:r"), posted.map { it.key })
    }

    @Test fun completingDeletingOrMovingRemovesTheShownNotification() {
        addTask("a"); addTask("b"); addTask("c", due = now + 61 * minute)
        remind("ra", "a", now + minute); remind("rb", "b", now + minute)
        sync()
        now += 2 * minute
        sync()
        assertEquals(setOf("manual:ra", "manual:rb", "due:c:${now + 59 * minute}"), shown)
        addTask("a", completed = true)
        data = data.copy(tasks = data.tasks + ("b" to data.tasks.getValue("b").copy(deletedAtUtcMillis = now)))
        data = data.copy(tasks = data.tasks + ("c" to data.tasks.getValue("c").copy(dueAtUtcMillis = now + 24 * 60 * minute)))
        sync()
        assertTrue(shown.isEmpty())
    }

    @Test fun changingTheAppSettingMovesDueReminders() {
        addTask("t", due = now + 120 * minute)
        sync()
        assertEquals(now + 60 * minute, alarms.last())
        appLead = DueReminder.OFF
        sync()
        assertNull(alarms.last())
    }

    @Test fun aSnoozeShowsTheReminderAgainOnceAndIsThenForgotten() {
        addTask("t")
        remind("r", "t", now + minute)
        sync()
        now += 2 * minute
        sync()
        saved = saved.copy(snoozes = listOf(SnoozedReminder("manual:r", now + 10 * minute)))
        sync()
        assertEquals(now + 10 * minute, alarms.last())
        now += 11 * minute
        sync()
        assertEquals(listOf("manual:r", "manual:r"), posted.map { it.key })
        assertTrue(posted.last().snoozed)
        assertTrue(saved.snoozes.isEmpty())
    }

    @Test fun snoozeHidesTheReminderAndShowsItAgainLater() {
        addTask("t")
        remind("r", "t", now + minute)
        sync()
        now += 2 * minute
        sync()
        runBlocking { engine.snooze("manual:r") }
        assertTrue(shown.isEmpty())
        assertEquals(now + TaskReminderEngine.SNOOZE_MINUTES * minute, alarms.last())
        // Snoozing again moves the snooze instead of adding one.
        now += minute
        runBlocking { engine.snooze("manual:r") }
        assertEquals(listOf(SnoozedReminder("manual:r", now + TaskReminderEngine.SNOOZE_MINUTES * minute)), saved.snoozes)
        now += TaskReminderEngine.SNOOZE_MINUTES * minute
        sync()
        assertEquals(setOf("manual:r"), shown)
        assertEquals(2, posted.size)
    }

    @Test fun dismissHidesTheReminderWithoutChangingTheTask() {
        addTask("t")
        remind("r", "t", now + minute)
        sync()
        now += 2 * minute
        sync()
        runBlocking { engine.dismiss("manual:r") }
        assertTrue(shown.isEmpty())
        assertEquals(1, posted.size)
    }
}
