// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.tasks.domain.DueReminder
import com.lavacrafter.notes.tasks.editor.EditorCommit
import com.lavacrafter.notes.tasks.editor.EditorReminder
import com.lavacrafter.notes.tasks.editor.TaskEditValues
import com.lavacrafter.notes.tasks.editor.TaskEditorSession
import com.lavacrafter.notes.tasks.reminders.SharedPreferencesReminderState
import com.lavacrafter.notes.tasks.reminders.SystemReminderNotifications
import com.lavacrafter.notes.tasks.reminders.TaskReminderPlanner
import com.lavacrafter.notes.tasks.reminders.canScheduleExactReminders
import com.lavacrafter.notes.tasks.shortcuts.taskOpenIntent
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Task reminders on a real device, with the app running: a reminder becomes a notification with
 * its own text, tapping it opens the task on its board, and its Done and snooze buttons work.
 *
 *   ./gradlew deviceAcceptance -Psuite=task-reminders
 *
 * [TaskReminderColdDeviceTest] covers the same after the process was stopped.
 */
class TaskReminderDeviceTest {
    // Started in the app's own task, as from the launcher, so a reminder reaches this activity.
    @get:Rule val compose = run {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val rule = androidx.test.ext.junit.rules.ActivityScenarioRule<MainActivity>(launchIntent(context)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
        androidx.compose.ui.test.junit4.v2.AndroidComposeTestRule(rule) { owner ->
            var activity: MainActivity? = null
            owner.scenario.onActivity { activity = it }
            requireNotNull(activity)
        }
    }

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val container get() = (context.applicationContext as LavaNoteApplication).appContainer
    private val repo get() = container.taskRepository
    private val device get() = UiDevice.getInstance(instrumentation)
    private val suffix = UUID.randomUUID().toString().take(8)

    @Before fun before() {
        allowNotifications()
        compose.runOnUiThread { compose.activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        Log.i(TAG, "sdk=${Build.VERSION.SDK_INT} exactAlarms=${canScheduleExactReminders(context)}")
    }

    @After fun after(): Unit = runBlocking {
        // MainActivity keeps the latest intent it was sent. ActivityScenario follows the activity only
        // while that intent is the one it started it with, so give that one back before the rule closes it.
        context.startActivity(launchIntent(context).addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
        waitUntil("the activity to take its first intent back", timeoutMillis = 15_000) {
            var back = false
            compose.runOnUiThread { back = compose.activity.intent.filterEquals(launchIntent(context)) }
            back
        }
        repo.snapshot().tasks.values.filter { it.title.contains(suffix) }.forEach {
            if (it.deletedAtUtcMillis == null) repo.delete(setOf(it.id))
            repo.permanentlyDelete(setOf(it.id))
        }
        // The engine cancels the notifications of reminders that are gone.
        container.taskReminders.sync()
    }

    @Test fun manualReminderShowsItsTextAndOpensTheTaskOnItsBoard(): Unit = runBlocking {
        val title = "Reminder task $suffix"
        val message = "Bring the printed slides $suffix"
        val (id, key) = taskWithReminder(title, message, inMillis = 3_000)
        val shown = waitForReminder(key, syncAfterMillis = 3_000)
        assertEquals(message, shown.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) assertEquals(SystemReminderNotifications.MANUAL_CHANNEL, shown.notification.channelId)
        assertEquals(2, shown.notification.actions?.size)

        shown.notification.contentIntent.send()
        assertEditorShows(title)
        Log.i(TAG, "manual reminder $id opened its task")
    }

    @Test fun dueReminderUsesTheDueChannelAndTheTaskTitle(): Unit = runBlocking {
        val title = "Due task $suffix"
        val due = System.currentTimeMillis() + 3_000
        val id = save(TaskEditValues(title = title, dueAtUtcMillis = due, dueReminderLeadMinutes = 0))
        val shown = waitForReminder(TaskReminderPlanner.dueKey(repo.snapshot().tasks.getValue(id)), syncAfterMillis = 3_000)
        assertEquals(title, shown.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) assertEquals(SystemReminderNotifications.DUE_CHANNEL, shown.notification.channelId)
    }

    @Test fun tappingTheReminderInTheNotificationShadeOpensTheTask(): Unit = runBlocking {
        val title = "Shade task $suffix"
        val message = "Shade reminder $suffix"
        val (_, key) = taskWithReminder(title, message, inMillis = 3_000)
        waitForReminder(key, syncAfterMillis = 3_000)
        device.pressHome()
        assertTrue(device.openNotification())
        assertNotNull("The reminder should be in the notification shade", device.wait(Until.findObject(By.text(message)), 10_000))
        // The shade may still be settling and redraw the entry; find it again until the tap lands.
        waitUntil("the app to come to the front", timeoutMillis = 15_000) {
            try { device.findObject(By.text(message))?.click() } catch (_: StaleObjectException) {}
            device.wait(Until.hasObject(By.pkg(context.packageName).depth(0)), 1_000) && device.currentPackageName == context.packageName
        }
        assertEditorShows(title)
    }

    @Test fun doneButtonCompletesTheTaskAndHidesTheReminder(): Unit = runBlocking {
        val (id, key) = taskWithReminder("Done task $suffix", "", inMillis = 3_000)
        val shown = waitForReminder(key, syncAfterMillis = 3_000)
        shown.notification.actions[0].actionIntent.send()
        waitUntil("the task to be completed") { runBlocking { repo.snapshot().isCompleted(id) } }
        waitUntil("the reminder to be hidden") { reminder(key) == null }
    }

    @Test fun snoozeButtonHidesTheReminderAndShowsItAgainLater(): Unit = runBlocking {
        val (_, key) = taskWithReminder("Snooze task $suffix", "", inMillis = 3_000)
        val shown = waitForReminder(key, syncAfterMillis = 3_000)
        val before = System.currentTimeMillis()
        shown.notification.actions[1].actionIntent.send()
        waitUntil("the reminder to be hidden") { reminder(key) == null }
        val snooze = SharedPreferencesReminderState(context).load().snoozes.single { it.key == key }
        assertTrue("Snoozed for about ten minutes: ${snooze.atUtcMillis - before}",
            snooze.atUtcMillis - before in 9 * 60_000L..11 * 60_000L)
    }

    @Test fun alarmShowsTheReminderWithoutTheApp(): Unit = runBlocking {
        assumeTrue("Exact alarms are not allowed for this app on this device", canScheduleExactReminders(context))
        val (_, key) = taskWithReminder("Alarm task $suffix", "Alarm reminder $suffix", inMillis = 5_000)
        device.pressHome()
        // No sync from here: only the alarm can show it.
        val started = SystemClock.elapsedRealtime()
        waitUntil("the alarm to show the reminder", timeoutMillis = 30_000) { reminder(key) != null }
        Log.i(TAG, "alarm reminder shown ${SystemClock.elapsedRealtime() - started} ms after saving, due after 5000 ms")
    }

    @Test fun reminderOfATaskInTrashOpensOnlyTheBoard(): Unit = runBlocking {
        val title = "Trashed task $suffix"
        val (id, _) = taskWithReminder(title, "", inMillis = 60 * 60_000)
        repo.delete(setOf(id))
        compose.runOnUiThread { context.startActivity(taskOpenIntent(context, id, TaskReminderPlanner.manualKey(id))) }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("task-board-menu").fetchSemanticsNodes().isNotEmpty() }
        SystemClock.sleep(1_000)
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithTag("task-detail-title").fetchSemanticsNodes().isEmpty())
    }

    @Test fun completedTaskLosesItsShownReminder(): Unit = runBlocking {
        val (id, key) = taskWithReminder("Completed task $suffix", "", inMillis = 3_000)
        waitForReminder(key, syncAfterMillis = 3_000)
        repo.complete(id)
        waitUntil("the reminder of the completed task to be hidden") { reminder(key) == null }
    }

    private fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        assumeTrue("Notifications are turned off for the app", context.getSystemService(NotificationManager::class.java).areNotificationsEnabled())
    }

    private suspend fun save(value: TaskEditValues): String {
        val commit = repo.saveEditor(TaskEditorSession("reminder-device-${UUID.randomUUID()}", creationId = UUID.randomUUID().toString(), value = value))
        return (commit as EditorCommit.Saved).taskId
    }

    /** A task with one manual reminder [inMillis] from now; returns the task id and the reminder key. */
    private suspend fun taskWithReminder(title: String, message: String, inMillis: Long): Pair<String, String> {
        val reminderId = UUID.randomUUID().toString()
        val id = save(TaskEditValues(title = title, dueReminderLeadMinutes = DueReminder.OFF,
            reminders = listOf(EditorReminder(reminderId, System.currentTimeMillis() + inMillis, message))))
        return id to TaskReminderPlanner.manualKey(reminderId)
    }

    private fun reminder(key: String): StatusBarNotification? = context.getSystemService(NotificationManager::class.java)
        .activeNotifications.firstOrNull { it.id == SystemReminderNotifications.NOTIFICATION_ID && it.tag == "task-reminder:$key" }

    /** Waits for the reminder's time, syncs as the app does after a data change or an alarm, and returns its notification. */
    private suspend fun waitForReminder(key: String, syncAfterMillis: Long): StatusBarNotification {
        SystemClock.sleep(syncAfterMillis + 500)
        container.taskReminders.sync()
        waitUntil("reminder $key to be shown") { reminder(key) != null }
        return requireNotNull(reminder(key))
    }

    private fun waitUntil(what: String, timeoutMillis: Long = 10_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Timed out waiting for $what" }
            SystemClock.sleep(100)
        }
    }

    private fun assertEditorShows(title: String) {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("task-detail-title").fetchSemanticsNodes().any { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == title } == true
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("task-board-menu").fetchSemanticsNodes().isNotEmpty() }
    }

    private companion object {
        const val TAG = "TaskReminderDeviceTest"
        fun launchIntent(context: android.content.Context) = android.content.Intent(context, MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
