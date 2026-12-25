// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.editor.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lavacrafter.notes.markdown.WebLinks
import com.lavacrafter.notes.tasks.editor.*
import com.lavacrafter.notes.ui.adaptive.*
import kotlinx.coroutines.launch

@Composable
fun TaskEditorRoute(
    viewModel: TaskEditorViewModel,
    windowClass: LavaWindowClass,
    onClose: () -> Unit,
    onSaved: (String) -> Unit,
    onOpenTarget: suspend (com.lavacrafter.notes.references.ResolvedTarget) -> Unit,
) {
    val shortcutEditors = com.lavacrafter.notes.tasks.shortcuts.LocalTaskShortcutEditors.current
    DisposableEffect(shortcutEditors, viewModel) {
        shortcutEditors?.active?.add(viewModel)
        onDispose { shortcutEditors?.active?.remove(viewModel) }
    }
    val state by viewModel.state.collectAsState()
    val choices by viewModel.choices.collectAsState()
    val folders by viewModel.folders.collectAsState()
    val notes by viewModel.notes.collectAsState()
    val recentNoteIds by viewModel.recentNoteIds.collectAsState()
    val appDueReminderLead by viewModel.appDueReminderLead.collectAsState()
    // The first reminder set in this editor asks for the notification permission, if it is missing.
    val requestNotifications = com.lavacrafter.notes.tasks.reminders.rememberNotificationPermissionRequest()
    var askedForNotifications by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val edit: ((TaskEditValues) -> TaskEditValues) -> Unit = { transform ->
        val before = viewModel.state.value.session?.value
        viewModel.edit(transform)
        val after = viewModel.state.value.session?.value
        if (!askedForNotifications && before != null && after != null && setsReminder(before, after)) {
            askedForNotifications = true
            requestNotifications()
        }
    }
    val context = LocalContext.current
    val currentOnClose by rememberUpdatedState(onClose)
    val currentOnSaved by rememberUpdatedState(onSaved)
    val currentOnOpenTarget by rememberUpdatedState(onOpenTarget)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    DisposableEffect(lifecycle, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) scope.launch { viewModel.flushPending() }
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refresh()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is TaskEditorEvent.Saved -> currentOnSaved(event.taskId)
                is TaskEditorEvent.ActionSucceeded -> {
                    currentOnSaved(event.taskId)
                    android.widget.Toast.makeText(context.applicationContext, when (event.action) {
                        TaskDetailAction.Complete -> com.lavacrafter.notes.R.string.task_feedback_completed
                        TaskDetailAction.Reopen -> com.lavacrafter.notes.R.string.task_feedback_reopened
                        TaskDetailAction.Copy -> com.lavacrafter.notes.R.string.task_feedback_copied
                        TaskDetailAction.Delete -> com.lavacrafter.notes.R.string.task_feedback_deleted
                        TaskDetailAction.Restore -> com.lavacrafter.notes.R.string.task_feedback_restored
                        TaskDetailAction.PermanentlyDelete -> com.lavacrafter.notes.R.string.task_feedback_permanently_deleted
                        is TaskDetailAction.Move -> com.lavacrafter.notes.R.string.task_feedback_moved
                        is TaskDetailAction.Membership -> com.lavacrafter.notes.R.string.task_feedback_boards
                        is TaskDetailAction.CreateBoard -> com.lavacrafter.notes.R.string.task_feedback_board_created
                    }, android.widget.Toast.LENGTH_SHORT).show()
                }
                TaskEditorEvent.DraftRetained -> android.widget.Toast.makeText(context,
                    com.lavacrafter.notes.R.string.task_editor_draft_retained, android.widget.Toast.LENGTH_LONG).show()
                TaskEditorEvent.Closed -> currentOnClose()
                is TaskEditorEvent.OpenTarget -> try { currentOnOpenTarget(event.target) }
                    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (failure: Exception) { viewModel.reportFailure(failure) }
                is TaskEditorEvent.OpenWebLink -> {
                    val uri = runCatching { Uri.parse(event.url) }.getOrNull()
                    if (uri != null && WebLinks.allowed(event.url) && uri.scheme?.lowercase() in setOf("http", "https")) {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }.onFailure(viewModel::reportFailure)
                    }
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface), contentAlignment = androidx.compose.ui.Alignment.TopCenter) {
        val max = when (windowClass.width) { LavaWindowWidthClass.COMPACT -> maxWidth; LavaWindowWidthClass.MEDIUM -> 760.dp; LavaWindowWidthClass.EXPANDED -> 920.dp }
        TaskEditorScreen(state, choices, folders, viewModel.presentations, viewModel.time,
            onEdit = edit, onRequestLeave = viewModel::requestLeave,
            onReloadLatest = viewModel::reloadLatest, onDismissError = viewModel::dismissError,
            onAddTarget = { identity, role, replacing -> viewModel.addTarget(identity, role, replacing) },
            onRemoveLink = viewModel::removeLink,
            onCreateLinkedNote = viewModel::createLinkedNote,
            onCreateFolder = { name, parentId -> viewModel.createFolder(name, parentId) },
            linkPolicy = viewModel.linkPolicy,
            onBeginEdit = viewModel::beginEditing, onFinishEdit = viewModel::finishEditing, onAction = viewModel::performTaskAction,
            notes = notes, recentNoteIds = recentNoteIds, appDueReminderLeadMinutes = appDueReminderLead,
            modifier = Modifier.widthIn(max = max).fillMaxWidth())
    }
}

/** Whether an edit adds a reminder or turns the task's due reminder on, so notifications are wanted. */
internal fun setsReminder(before: TaskEditValues, after: TaskEditValues): Boolean =
    after.reminders.any { reminder -> before.reminders.none { it.id == reminder.id } } ||
        (after.dueReminderLeadMinutes != before.dueReminderLeadMinutes &&
            after.dueReminderLeadMinutes != com.lavacrafter.notes.tasks.domain.DueReminder.OFF)
