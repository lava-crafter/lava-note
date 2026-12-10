// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.reminders

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsClickableItem
import com.lavacrafter.notes.SettingsGroup
import com.lavacrafter.notes.SettingsSwitchItem
import com.lavacrafter.notes.tasks.domain.DueReminder
import com.lavacrafter.notes.tasks.editor.ui.dueReminderLeadLabel

fun notificationsAllowed(context: Context) = NotificationManagerCompat.from(context).areNotificationsEnabled()

private fun notificationSettingsIntent(context: Context): Intent =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))

/**
 * Asks for the notification permission on Android 13 and later when it has not been granted. When
 * [openSettingsIfRefused] is set and the user refuses (or Android no longer asks), opens the app's
 * notification settings instead.
 */
@Composable
fun rememberNotificationPermissionRequest(openSettingsIfRefused: Boolean = false): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted && openSettingsIfRefused) runCatching { context.startActivity(notificationSettingsIntent(context)) }
    }
    return remember(context, launcher) {
        {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && ContextCompat.checkSelfPermission(context,
                    Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else if (openSettingsIfRefused && !notificationsAllowed(context)) {
                runCatching { context.startActivity(notificationSettingsIntent(context)) }
            }
        }
    }
}

/** The app's due reminder setting, and what stops reminders from showing on time. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskReminderSettings(leadMinutes: Int, onLeadChange: (Int) -> Unit) {
    val context = LocalContext.current
    var notifications by remember { mutableStateOf(notificationsAllowed(context)) }
    var exact by remember { mutableStateOf(canScheduleExactReminders(context)) }
    LifecycleResumeEffect(context) {
        notifications = notificationsAllowed(context)
        exact = canScheduleExactReminders(context)
        onPauseOrDispose { }
    }
    val requestNotifications = rememberNotificationPermissionRequest(openSettingsIfRefused = true)
    val enabled = leadMinutes != DueReminder.OFF
    SettingsGroup(stringResource(R.string.task_reminder_settings_title)) {
        SettingsSwitchItem(
            title = stringResource(R.string.task_reminder_settings_due),
            description = stringResource(R.string.task_reminder_settings_due_description),
            icon = Icons.Default.Notifications,
            checked = enabled,
            onCheckedChange = { on ->
                onLeadChange(if (on) DueReminder.DEFAULT_APP_LEAD_MINUTES else DueReminder.OFF)
                if (on && !notifications) requestNotifications()
            },
            tag = "settings-action-task-due-reminders",
        )
        if (enabled) {
            Text(stringResource(R.string.task_reminder_settings_lead), style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = 16.dp))
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (DueReminder.LEADS + listOf(leadMinutes).filter { it !in DueReminder.LEADS }).forEach { lead ->
                    FilterChip(selected = lead == leadMinutes, onClick = { onLeadChange(lead) }, label = { Text(dueReminderLeadLabel(lead)) },
                        modifier = Modifier.testTag("settings-action-task-due-reminder-lead:$lead"))
                }
            }
            Text(stringResource(R.string.task_reminder_date_only_hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        if (!notifications) SettingsClickableItem(
            title = stringResource(R.string.task_reminder_settings_notifications_off),
            description = stringResource(R.string.task_reminder_settings_notifications_off_description),
            icon = Icons.Default.NotificationsOff, onClick = requestNotifications,
            tag = "settings-action-task-allow-notifications",
        )
        if (!exact && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) SettingsClickableItem(
            title = stringResource(R.string.task_reminder_settings_exact_off),
            description = stringResource(R.string.task_reminder_settings_exact_off_description),
            icon = Icons.Default.Alarm,
            onClick = {
                runCatching { context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    Uri.fromParts("package", context.packageName, null))) }
            },
            tag = "settings-action-task-allow-exact-alarms",
        )
    }
}
