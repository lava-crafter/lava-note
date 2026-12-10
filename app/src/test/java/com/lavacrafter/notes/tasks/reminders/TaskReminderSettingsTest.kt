// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.reminders

import android.app.NotificationManager
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lavacrafter.notes.tasks.domain.DueReminder
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TaskReminderSettingsTest {
    @get:Rule val compose = createComposeRule()

    private fun show(): androidx.compose.runtime.MutableIntState {
        val lead = mutableIntStateOf(DueReminder.DEFAULT_APP_LEAD_MINUTES)
        compose.setContent { MaterialTheme { Column { TaskReminderSettings(lead.intValue) { lead.intValue = it } } } }
        return lead
    }

    @Test fun switchTurnsDueRemindersOffAndBackOnAtTheDefaultAndChipsChooseTheLead() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val lead = show()
        compose.onNodeWithTag("settings-action-task-due-reminder-lead:60").assertIsSelected()
        compose.onNodeWithTag("settings-action-task-due-reminder-lead:1440").performClick()
        assertEquals(24 * 60, lead.intValue)
        compose.onNodeWithTag("settings-action-task-due-reminders").performClick()
        assertEquals(DueReminder.OFF, lead.intValue)
        compose.onNodeWithTag("settings-action-task-due-reminder-lead:60").assertDoesNotExist()
        compose.onNodeWithTag("settings-action-task-due-reminders").performClick()
        assertEquals(DueReminder.DEFAULT_APP_LEAD_MINUTES, lead.intValue)
        compose.onNodeWithTag("settings-action-task-allow-notifications").assertDoesNotExist()
        compose.onNodeWithTag("settings-action-task-allow-exact-alarms").assertDoesNotExist()
    }

    @Test fun missingPermissionsAreShownAsRowsToFixThem() {
        shadowOf(RuntimeEnvironment.getApplication().getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        show()
        compose.onNodeWithTag("settings-action-task-allow-notifications").assertExists()
        compose.onNodeWithTag("settings-action-task-allow-exact-alarms").assertExists()
    }
}
