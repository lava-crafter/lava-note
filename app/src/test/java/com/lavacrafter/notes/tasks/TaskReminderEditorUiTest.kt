// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lavacrafter.notes.R
import com.lavacrafter.notes.references.TargetPresentations
import com.lavacrafter.notes.tasks.domain.DueReminder
import com.lavacrafter.notes.tasks.domain.TaskDefaults
import com.lavacrafter.notes.tasks.domain.TaskTime
import com.lavacrafter.notes.tasks.editor.*
import com.lavacrafter.notes.tasks.editor.ui.TaskEditorScreen
import java.time.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TaskReminderEditorUiTest {
    @get:Rule val compose = createComposeRule()
    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = LocalDateTime.of(2026, 12, 9, 14, 20).atZone(zone).toInstant()
    private val time = TaskTime(Clock.fixed(now, ZoneOffset.UTC)) { zone }
    private val context = RuntimeEnvironment.getApplication()
    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun millis(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    private fun show(initial: TaskEditValues, editing: Boolean = true, appLead: Int? = null): androidx.compose.runtime.MutableState<TaskEditValues> {
        val value = mutableStateOf(initial)
        compose.setContent {
            MaterialTheme {
                TaskEditorScreen(
                    TaskEditorUiState(session = TaskEditorSession("s", "task", "c", value = value.value), snapshot = TaskDefaults.snapshot(),
                        loading = false, editing = editing),
                    emptyList(), emptyList(), TargetPresentations(emptyList()), time,
                    onEdit = { transform -> value.value = transform(value.value) }, onRequestLeave = {}, onReloadLatest = {},
                    onDismissError = {}, onAddTarget = { _, _, _ -> }, onRemoveLink = {}, onCreateLinkedNote = { _, _, _ -> },
                    appDueReminderLeadMinutes = appLead,
                )
            }
        }
        return value
    }

    @Test fun addEditAndRemoveAReminderWithItsMessage() {
        val value = show(TaskEditValues(title = "Pay rent"))
        compose.onNodeWithTag("task-editor-action-add-reminder").performScrollTo().performClick()
        // A new reminder starts at the next full hour, which has not passed.
        compose.onNodeWithTag("task-reminder-date").assertTextEquals("2026-12-09")
        compose.onNodeWithTag("task-reminder-time").assertTextEquals("15:00")
        compose.onNodeWithTag("task-reminder-past").assertDoesNotExist()
        compose.onNodeWithTag("task-reminder-message").performTextInput("  Transfer today  ")
        compose.onNodeWithText(string(R.string.common_confirm)).performClick()
        val added = value.value.reminders.single()
        assertEquals(EditorReminder(added.id, millis("2026-12-09T15:00"), "Transfer today"), added)
        compose.onNodeWithTag("task-editor-reminder:${added.id}").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("2026-12-09 15:00").assertExists()

        compose.onNodeWithTag("task-editor-reminder-edit:${added.id}").performClick()
        compose.onNodeWithTag("task-reminder-message").performTextClearance()
        compose.onNodeWithText(string(R.string.common_confirm)).performClick()
        assertEquals(listOf(added.copy(message = "")), value.value.reminders)
        compose.onNodeWithText(string(R.string.task_reminder_shows_title)).assertExists()

        compose.onNodeWithTag("task-editor-reminder-remove:${added.id}").performScrollTo().performClick()
        assertTrue(value.value.reminders.isEmpty())
    }

    @Test fun pastReminderIsMarkedAndTooLongMessageCannotBeConfirmed() {
        val past = EditorReminder("past", millis("2026-12-09T08:00"), "Morning")
        val value = show(TaskEditValues(title = "Task", reminders = listOf(past)))
        compose.onNodeWithText("2026-12-09 08:00 · ${string(R.string.task_reminder_passed)}").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("task-editor-reminder-edit:past").performClick()
        compose.onNodeWithTag("task-reminder-past").assertIsDisplayed()
        compose.onNodeWithTag("task-reminder-message").performTextInput("x".repeat(200))
        compose.onNodeWithText(string(R.string.common_confirm)).assertIsNotEnabled()
        compose.onNodeWithText(string(R.string.common_cancel)).performClick()
        assertEquals(listOf(past), value.value.reminders)
    }

    @Test fun dueReminderChoiceShowsOnlyWithADueDateAndSetsTheTasksLead() {
        val value = show(TaskEditValues(title = "Task"), appLead = 60)
        compose.onNodeWithTag("task-editor-due-reminder:default").assertDoesNotExist()
        value.value = value.value.copy(dueAtUtcMillis = millis("2026-12-10T23:59"), dueDateOnly = true)
        val followLabel = string(R.string.task_reminder_due_default_value,
            context.resources.getQuantityString(R.plurals.task_reminder_lead_hours, 1, 1))
        compose.onNodeWithTag("task-editor-due-reminder:default").performScrollTo().assertIsSelected().assertTextEquals(followLabel)
        compose.onNodeWithText(string(R.string.task_reminder_date_only_hint)).assertExists()
        compose.onNodeWithTag("task-editor-due-reminder:off").performScrollTo().performClick()
        assertEquals(DueReminder.OFF, value.value.dueReminderLeadMinutes)
        compose.onNodeWithTag("task-editor-due-reminder:1440").performScrollTo().performClick()
        assertEquals(24 * 60, value.value.dueReminderLeadMinutes)
        compose.onNodeWithTag("task-editor-due-reminder:default").performScrollTo().performClick()
        assertNull(value.value.dueReminderLeadMinutes)
        // A lead the editor does not offer, such as one from a backup, stays shown and selected.
        value.value = value.value.copy(dueReminderLeadMinutes = 45, dueDateOnly = false)
        compose.onNodeWithTag("task-editor-due-reminder:45").performScrollTo().assertIsSelected()
        compose.onNodeWithText(string(R.string.task_reminder_date_only_hint)).assertDoesNotExist()
    }

    @Test fun readingSummaryCountsRemindersAndNamesTheNextOne() {
        show(TaskEditValues(title = "Task", reminders = listOf(EditorReminder("a", millis("2026-12-09T08:00")),
            EditorReminder("b", millis("2026-12-11T09:30")))), editing = false)
        compose.onNodeWithTag("task-detail-reminders").assertTextEquals(
            context.resources.getQuantityString(R.plurals.task_reminder_summary_next, 2, 2, "2026-12-11 09:30"))
    }
}
