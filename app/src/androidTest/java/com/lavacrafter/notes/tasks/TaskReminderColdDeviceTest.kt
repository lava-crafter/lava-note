// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.R
import com.lavacrafter.notes.tasks.domain.DueReminder
import com.lavacrafter.notes.tasks.editor.EditorCommit
import com.lavacrafter.notes.tasks.editor.EditorReminder
import com.lavacrafter.notes.tasks.editor.TaskEditValues
import com.lavacrafter.notes.tasks.editor.TaskEditorSession
import com.lavacrafter.notes.tasks.reminders.AlarmManagerReminderAlarm
import com.lavacrafter.notes.tasks.reminders.SharedPreferencesReminderState
import com.lavacrafter.notes.tasks.reminders.SystemReminderNotifications
import com.lavacrafter.notes.tasks.reminders.TaskReminderPlanner
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Task reminders across a stopped process. The two halves run in separate processes:
 *
 *   ./gradlew deviceAcceptance -Psuite=task-reminders-cold
 *
 * [prepare] saves a task with a reminder a few seconds later and lets the app sync, so the device
 * remembers reminders as shown up to a time before it, then removes the alarm: the reminder must
 * not come while this half is still alive. The process is then stopped. [assertAfterRestart], in a
 * new process after the reminder's time: the reminder is shown, and tapping it opens the task with
 * no activity left from before. Whether the restart itself showed the missed reminder depends on
 * how fast the new process started; the log line says which happened.
 */
class TaskReminderColdDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val container get() = (context.applicationContext as LavaNoteApplication).appContainer
    private val file get() = File(context.noBackupFilesDir, "task-reminder-cold.json")

    @Serializable private data class Fixture(val taskId: String, val title: String, val message: String, val key: String,
        val atUtcMillis: Long, val shownThroughUtcMillis: Long, val pid: Int)

    @Test fun prepare(): Unit = runBlocking {
        check(!file.exists()) { "Clean up the previous cold-start reminder fixture before preparing again" }
        val suffix = UUID.randomUUID().toString().take(8)
        val title = "Cold reminder task $suffix"
        val message = "Cold reminder $suffix"
        val reminderId = UUID.randomUUID().toString()
        val at = System.currentTimeMillis() + REMINDER_DELAY_MILLIS
        val commit = container.taskRepository.saveEditor(TaskEditorSession("reminder-cold-$suffix", creationId = UUID.randomUUID().toString(),
            value = TaskEditValues(title = title, dueReminderLeadMinutes = DueReminder.OFF, reminders = listOf(EditorReminder(reminderId, at, message)))))
        val taskId = (commit as EditorCommit.Saved).taskId
        container.taskReminders.sync()
        // Let the app's own sync after the save finish, then take the alarm away.
        SystemClock.sleep(1_000)
        AlarmManagerReminderAlarm(context).schedule(null)
        val shownThrough = requireNotNull(SharedPreferencesReminderState(context).load().shownThroughUtcMillis)
        assertTrue("The reminder must still be ahead when the process stops", shownThrough < at)
        file.writeText(Json.encodeToString(Fixture.serializer(), Fixture(taskId, title, message, TaskReminderPlanner.manualKey(reminderId),
            at, shownThrough, android.os.Process.myPid())))
        Log.i(TAG, "prepared reminder at $at, shown through $shownThrough")
    }

    @Test fun assertAfterRestart() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("taskReminderColdAssert") == "true")
        val fixture = Json.decodeFromString(Fixture.serializer(), file.readText())
        try {
            assertNotEquals("The assert half must run in a new process", fixture.pid, android.os.Process.myPid())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
            }
            val manager = context.getSystemService(NotificationManager::class.java)
            assumeTrue("Notifications are turned off for the app", manager.areNotificationsEnabled())
            val tag = "task-reminder:${fixture.key}"
            fun shown() = manager.activeNotifications.firstOrNull { it.id == SystemReminderNotifications.NOTIFICATION_ID && it.tag == tag }
            fun waitShown(millis: Long) {
                val deadline = SystemClock.elapsedRealtime() + millis
                while (shown() == null && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
            }
            val startedAfterReminder = requireNotNull(SharedPreferencesReminderState(context).load().shownThroughUtcMillis) >= fixture.atUtcMillis
            SystemClock.sleep((fixture.atUtcMillis - System.currentTimeMillis() + 500).coerceAtLeast(0))
            waitShown(3_000)
            val shownByApp = shown() != null
            // Otherwise the next sync (a data change or an alarm) shows it; this one stands for it.
            if (!shownByApp) runBlocking { container.taskReminders.sync() }
            waitShown(10_000)
            Log.i(TAG, "restart synced after the reminder time: $startedAfterReminder; shown without a test sync: $shownByApp")
            if (startedAfterReminder) assertTrue("The restart should show the reminder missed while stopped", shownByApp)
            val notification = requireNotNull(shown()) { "The reminder should be shown after the restart" }.notification
            assertEquals(fixture.message, notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())

            val device = UiDevice.getInstance(instrumentation)
            notification.contentIntent.send()
            val until = SystemClock.elapsedRealtime() + 15_000
            while (device.currentPackageName != context.packageName && SystemClock.elapsedRealtime() < until) SystemClock.sleep(100)
            assertEquals(context.packageName, device.currentPackageName)
            // The board shows the title too; the reminder summary is only in the open task.
            val summary = context.resources.getQuantityString(R.plurals.task_reminder_summary_passed, 1, 1)
            assertNotNull("The reminder should open its task", device.wait(Until.findObject(By.text(summary)), 15_000))
            assertNotNull(device.findObject(By.text(fixture.title)))
            Log.i(TAG, "cold reminder ${fixture.key} opened its task")
        } finally {
            runBlocking {
                container.taskRepository.delete(setOf(fixture.taskId))
                container.taskRepository.permanentlyDelete(setOf(fixture.taskId))
                container.taskReminders.sync()
            }
            check(file.delete())
        }
    }

    private companion object {
        const val TAG = "TaskReminderColdDeviceTest"
        /** Outlasts the prepare half (about 1.2 s); the force-stop and the new process usually take longer. */
        const val REMINDER_DELAY_MILLIS = 2_500L
    }
}
