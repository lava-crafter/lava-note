// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.editor.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import com.lavacrafter.notes.R
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.activity.compose.BackHandler
import com.lavacrafter.notes.library.BrowserNote
import com.lavacrafter.notes.library.ui.CreateFolder
import com.lavacrafter.notes.library.ui.FolderPicker
import com.lavacrafter.notes.library.ui.FolderPlace
import com.lavacrafter.notes.library.ui.rememberFolderPickerState
import com.lavacrafter.notes.library.FolderHierarchy
import com.lavacrafter.notes.library.ui.NoteBrowserDialog
import com.lavacrafter.notes.library.ui.NoteBrowser
import com.lavacrafter.notes.data.NoteEntity
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import com.lavacrafter.notes.ui.design.component.LavaDialog
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.markdown.*
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.editor.*
import java.time.Instant

/** State-driven editor form, intentionally independent of navigation and ViewModel. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskEditorScreen(
    state: TaskEditorUiState,
    choices: List<ResolvedTarget>,
    folders: List<FolderEntity>,
    presentations: TargetPresentations,
    time: TaskTime,
    onEdit: ((TaskEditValues) -> TaskEditValues) -> Unit,
    onRequestLeave: (EditorAction) -> Unit,
    onReloadLatest: () -> Unit,
    onDismissError: () -> Unit,
    onAddTarget: (ObjectIdentity, String, EditorLink?) -> Unit,
    onRemoveLink: (EditorLink) -> Unit,
    onCreateLinkedNote: (String, Long?, String) -> Unit,
    modifier: Modifier = Modifier,
    linkPolicy: TaskLinkPolicy = TaskLinkPolicy.library(),
    notes: List<NoteEntity> = emptyList(),
    recentNoteIds: List<Long> = emptyList(),
    extensionContent: @Composable ColumnScope.() -> Unit = {},
    onBeginEdit: () -> Unit = {},
    onFinishEdit: () -> Unit = {},
    onAction: (TaskDetailAction) -> Unit = {},
    /** The app's due reminder lead ([DueReminder.OFF] when off), shown on the "follow settings" choice; null when unknown. */
    appDueReminderLeadMinutes: Int? = null,
    onCreateFolder: CreateFolder? = null,
) {
    var showReloadConfirm by remember { mutableStateOf(false) }
    val session = state.session
    val value = session?.value
    val enabled = !state.loading && !state.busy && value != null
    var pickerRole by remember { mutableStateOf<String?>(null) }
    var replacing by remember { mutableStateOf<EditorLink?>(null) }
    var createRole by remember { mutableStateOf<String?>(null) }
    var newTitle by remember { mutableStateOf("") }
    val newNotePlace = rememberFolderPickerState(folders, FolderPlace(null))
    val newNoteFolder = remember(folders, newNotePlace.selected) { newNotePlace.chosen(FolderHierarchy(folders)) }
    // The dialog keeps the chosen folder for the next note, but not one that is gone, nor a name that was left behind.
    LaunchedEffect(createRole) {
        if (createRole == null) newNotePlace.newName = null
        else if (newNoteFolder == null) newNotePlace.selected = FolderPlace(null)
    }
    val browserState = rememberSaveableStateHolder()
    val requestLeaveSafely = onRequestLeave
    BackHandler { requestLeaveSafely(EditorAction.Close) }
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(stringResource(if (state.editing) R.string.task_editor_title else R.string.task_detail_title),
                style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = { onRequestLeave(EditorAction.Close) }, enabled = !state.busy) {
                Text(stringResource(R.string.task_editor_close))
            }
        }
        if (state.editing && !state.trashed && value != null) Button(onClick = onFinishEdit, enabled = enabled,
            modifier = Modifier.testTag("task-editor-done")) { Text(stringResource(R.string.task_editor_done)) }
        if (value != null) Row(Modifier.fillMaxWidth().testTag("task-editor-save-status-row"),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val failed = state.saveStatus in setOf(EditorSaveStatus.INVALID, EditorSaveStatus.FAILED, EditorSaveStatus.CONFLICT)
            val statusColor = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            Icon(when { state.busy || state.saving -> Icons.Default.Sync; failed -> Icons.Default.ErrorOutline
                state.saveStatus == EditorSaveStatus.SAVED -> Icons.Default.CheckCircle; else -> Icons.Default.Schedule },
                null, Modifier.size(18.dp), tint = statusColor)
            Text(stringResource(when {
                state.busy -> R.string.task_detail_working
                state.saving -> R.string.task_editor_saving
                state.saveStatus == EditorSaveStatus.SAVED -> R.string.task_editor_saved
                state.saveStatus == EditorSaveStatus.PENDING -> R.string.task_editor_save_pending
                state.saveStatus == EditorSaveStatus.INVALID -> R.string.task_editor_save_invalid
                state.saveStatus == EditorSaveStatus.CONFLICT -> R.string.task_editor_save_conflict
                else -> R.string.task_editor_save_failed
            }), color = statusColor, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f).testTag("task-editor-save-status"))
        }
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.error?.let { message -> Row { Text(message, Modifier.weight(1f), color = MaterialTheme.colorScheme.error); OutlinedButton(onClick = onDismissError) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_dismiss)) } } }
        if (state.session == null && !state.loading && !showReloadConfirm) {
            OutlinedButton(onClick = { showReloadConfirm = true }) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_reload)) }
        }
        if (state.conflicts.isNotEmpty()) {
            Text(stringResource(com.lavacrafter.notes.R.string.task_editor_conflicts, state.conflicts.joinToString()), color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = { showReloadConfirm = true }) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_reload)) }
        }
        if (value != null) {
            if (state.editing && !state.trashed) {
                OutlinedTextField(value.title, { text -> onEdit { it.copy(title = text) } }, label = { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_title_label)) }, singleLine = true, enabled = enabled, modifier = Modifier.fillMaxWidth().testTag("task-editor-title"))
                Text(stringResource(com.lavacrafter.notes.R.string.task_editor_description), style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(value.description, { text -> onEdit { it.copy(description = text) } }, label = { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_description_text)) }, enabled = enabled, minLines = 4, modifier = Modifier.fillMaxWidth().testTag("task-editor-description"))
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Switch(value.materialsEnabled, { checked -> onEdit { it.copy(materialsEnabled = checked) } }, enabled = enabled, modifier = Modifier.testTag("task-editor-materials-toggle"))
                    Text(stringResource(com.lavacrafter.notes.R.string.task_editor_materials))
                }
                if (value.materialsEnabled) OutlinedTextField(value.materials, { text -> onEdit { it.copy(materials = text, materialsFormat = TextFormat.MARKDOWN) } }, label = { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_materials_text)) }, enabled = enabled, minLines = 3, modifier = Modifier.fillMaxWidth().testTag("task-editor-materials"))
                TaskDateTimeInput(value, time, enabled, onEdit)
                if (value.hasDue()) TaskDueReminderInput(value, enabled, appDueReminderLeadMinutes, onEdit)
                TaskRemindersInput(value, time, enabled, onEdit)
                state.snapshot?.let { snapshot -> snapshot.groups.values.forEach { group ->
                    Text(group.name, style = MaterialTheme.typography.titleSmall)
                    val groupTags = snapshot.tags.values.filter { it.groupId == group.id }
                    if (group.selection == TagSelection.SINGLE) OutlinedButton(enabled = enabled, onClick = {
                        onEdit { it.copy(tagIds = it.tagIds - groupTags.map { tag -> tag.id }.toSet()) }
                    }, modifier = Modifier.testTag("task-editor-clear-tags:${group.id}")) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_clear)) }
                    groupTags.forEach { tag ->
                        val checked = tag.id in value.tagIds
                        val set: (Boolean) -> Unit = { selected -> onEdit { v ->
                            val ids = if (!selected) v.tagIds - tag.id else if (group.selection == TagSelection.SINGLE)
                                v.tagIds - groupTags.map { it.id }.toSet() + tag.id else v.tagIds + tag.id
                            v.copy(tagIds = ids)
                        } }
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            if (group.selection == TagSelection.SINGLE) RadioButton(checked, { set(true) }, enabled = enabled && (checked || tag.enabled), modifier = Modifier.testTag("task-editor-radio:${tag.id}"))
                            else Checkbox(checked, set, enabled = enabled && (checked || tag.enabled), modifier = Modifier.testTag("task-editor-checkbox:${tag.id}"))
                            Text(tag.name + if (!tag.enabled) " (${stringResource(com.lavacrafter.notes.R.string.task_editor_disabled)})" else "")
                        }
                    }
                } }
            } else {
                OutlinedCard(Modifier.fillMaxWidth().testTag("task-detail-summary")) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(value.title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.testTag("task-detail-title"))
                        value.dueAtUtcMillis?.let { due ->
                            Text(stringResource(R.string.task_detail_due, if (value.dueDateOnly) time.dateOf(due).toString() else Instant.ofEpochMilli(due).atZone(time.zone()).toLocalDateTime().toString().replace('T', ' ')), style = MaterialTheme.typography.bodyMedium)
                        }
                        TaskReminderSummary(value.reminders, time, Modifier.testTag("task-detail-reminders"))
                        state.snapshot?.tags?.values?.filter { it.id in value.tagIds }?.let { tags ->
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                tags.forEach { com.lavacrafter.notes.tasks.ui.TaskTagChip(it) }
                            }
                        }
                    }
                }
                TaskDetailActions(state, time, onAction, onEdit = onBeginEdit)
                TaskReadingSection(stringResource(R.string.task_editor_description), "task-detail-description-section") {
                    if (value.description.isBlank()) Text(stringResource(R.string.task_detail_no_description), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else MarkdownBody(value.description, { requestLeaveSafely(EditorAction.OpenWebLink(it)) }, "task-detail-description")
                }
                if (value.materialsEnabled) TaskReadingSection(stringResource(R.string.task_editor_materials), "task-detail-materials-section") {
                    if (value.materialsFormat == TextFormat.MARKDOWN) MarkdownBody(value.materials, { requestLeaveSafely(EditorAction.OpenWebLink(it)) }, "task-detail-materials")
                    else PlainTextContent(value.materials, { requestLeaveSafely(EditorAction.OpenWebLink(it)) }, Modifier.fillMaxWidth().testTag("task-detail-materials"))
                }
            }
            LinkSection(TaskLinkRoles.DESCRIPTION, state, presentations, enabled, { requestLeaveSafely(EditorAction.OpenTarget(it)) },
                onPick = { pickerRole = TaskLinkRoles.DESCRIPTION; replacing = it }, onRemove = onRemoveLink, onCreate = { createRole = TaskLinkRoles.DESCRIPTION })
            if (value.materialsEnabled) LinkSection(TaskLinkRoles.MATERIAL, state, presentations, enabled, { requestLeaveSafely(EditorAction.OpenTarget(it)) },
                onPick = { pickerRole = TaskLinkRoles.MATERIAL; replacing = it }, onRemove = onRemoveLink, onCreate = { createRole = TaskLinkRoles.MATERIAL })
            pickerRole?.let { role -> NoteBrowserDialog(
                title = stringResource(R.string.task_editor_choose_target), onDismiss = { pickerRole = null },
                actions = { OutlinedButton(onClick = { pickerRole = null }) { Text(stringResource(R.string.task_editor_cancel)) } },
            ) {
                val supported = choices.filter { it.availability == TargetAvailability.ACTIVE && linkPolicy.supports(role, it.identity.kind) }
                // The browser works with local IDs, like every other library browser and the recent list; a
                // choice names its note or folder by UUID. A choice whose note is not (yet) in [notes] is still
                // offered, at the top level and keyed by its UUID, which never looks like a local ID.
                val notesByUuid = notes.associateBy { it.uuid }
                val noteChoices = supported.filter { it.identity.kind == ObjectKinds.NOTE }
                    .associateBy { target -> notesByUuid[target.identity.id]?.id?.toString() ?: target.identity.id }
                browserState.SaveableStateProvider("link-$role") {
                    NoteBrowser(
                        folders = folders,
                        notes = noteChoices.map { (id, target) -> BrowserNote(id, presentations.present(target).label, notesByUuid[target.identity.id]?.folderId) },
                        onNoteSelected = { id -> noteChoices[id]?.let { onAddTarget(it.identity, role, replacing); pickerRole = null } },
                        recentNoteIds = recentNoteIds, modifier = Modifier.weight(1f),
                        onFolderSelected = if (!linkPolicy.supports(role, ObjectKinds.FOLDER)) null else { id ->
                            val folder = folders.firstOrNull { it.id == id }
                            supported.firstOrNull { folder != null && it.identity == ObjectIdentity(ObjectKinds.FOLDER, folder.uuid) }?.let {
                                onAddTarget(it.identity, role, replacing); pickerRole = null
                            }
                        },
                    )
                }
                supported.filter { it.identity.kind !in LIBRARY_KINDS }.forEach { target ->
                    TextButton(onClick = { onAddTarget(target.identity, role, replacing); pickerRole = null }) { Text(presentations.present(target).label) }
                }
            } }
            createRole?.let { role -> NoteBrowserDialog(
                title = stringResource(R.string.task_editor_create_note), onDismiss = { createRole = null; newTitle = "" },
                actions = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { createRole = null; newTitle = "" }) { Text(stringResource(R.string.task_editor_cancel)) }
                        Button(enabled = enabled && newTitle.isNotBlank() && newNotePlace.newName == null && newNoteFolder != null, onClick = {
                            onCreateLinkedNote(newTitle, newNoteFolder?.folderId, role); createRole = null; newTitle = ""
                        }) { Text(stringResource(R.string.task_editor_create)) }
                    }
                },
            ) { tight ->
                val focusManager = LocalFocusManager.current
                val keyboard = LocalSoftwareKeyboardController.current
                // There is room for one field, and that is the one of the new folder.
                if (!tight || newNotePlace.newName == null) OutlinedTextField(newTitle, { newTitle = it }, label = { Text(stringResource(R.string.task_editor_note_title)) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus(); keyboard?.hide() }))
                FolderPicker(folders, newNotePlace, Modifier.weight(1f), onCreateFolder = onCreateFolder)
            } }
        }
        extensionContent()
        if (state.busy || state.saving) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    }
    if (showReloadConfirm) LavaDialog(
        onDismissRequest = { showReloadConfirm = false },
        title = stringResource(com.lavacrafter.notes.R.string.task_editor_reload_title),
        text = stringResource(com.lavacrafter.notes.R.string.task_editor_reload_message),
        confirmLabel = stringResource(com.lavacrafter.notes.R.string.task_editor_reload),
        confirmEnabled = !state.busy,
        destructive = true,
        onConfirm = { showReloadConfirm = false; onReloadLatest() },
    )
}

@Composable private fun MarkdownBody(source: String, onLink: (String) -> Unit, tag: String) {
    var doc by remember(source) { mutableStateOf<MarkdownDocument?>(null) }
    LaunchedEffect(source) { doc = MarkdownEngine.parse(source) }
    doc?.let { MarkdownContent(it, onLink, Modifier.fillMaxWidth().testTag(tag)) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun LinkSection(role: String, state: TaskEditorUiState, presentations: TargetPresentations, enabled: Boolean, onOpen: (EditorLink) -> Unit, onPick: (EditorLink?) -> Unit, onRemove: (EditorLink) -> Unit, onCreate: () -> Unit) {
    val links = state.resolvedLinks.filter { it.link.role == role }
    if ((!state.editing || state.trashed) && links.isEmpty()) return
    OutlinedCard(Modifier.fillMaxWidth().testTag("task-detail-links:$role")) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Text(stringResource(if (role == TaskLinkRoles.DESCRIPTION) com.lavacrafter.notes.R.string.task_editor_description_link else com.lavacrafter.notes.R.string.task_editor_materials), style = MaterialTheme.typography.titleMedium)
    links.forEach { resolved ->
        val p = presentations.present(resolved.target)
        val inactive = resolved.link.invalidated || p.availability != TargetAvailability.ACTIVE
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("${p.label} · ${p.kindLabel}" + if (inactive) " · ${availabilityLabel(p.availability)}" else "")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!inactive) OutlinedButton(onClick = { onOpen(resolved.link) }) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_open)) }
                else Text(stringResource(com.lavacrafter.notes.R.string.task_editor_unavailable), color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (state.editing && !state.trashed) OutlinedButton(enabled = enabled, onClick = { onRemove(resolved.link) }) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_remove)) }
                if (state.editing && !state.trashed && inactive) OutlinedButton(enabled = enabled, onClick = { onPick(resolved.link) }) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_reconnect)) }
            }
        }
    }
    if (state.editing && !state.trashed) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { OutlinedButton(enabled = enabled, onClick = { onPick(null) }, modifier = Modifier.testTag("task-editor-add-$role")) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_add_target)) }; OutlinedButton(enabled = enabled, onClick = onCreate, modifier = Modifier.testTag("task-editor-create-$role")) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_create_note)) } }
    }
    }
}

@Composable private fun availabilityLabel(value: TargetAvailability): String = stringResource(when (value) {
    TargetAvailability.ACTIVE -> com.lavacrafter.notes.R.string.task_editor_active
    TargetAvailability.IN_TRASH -> com.lavacrafter.notes.R.string.task_editor_in_trash
    TargetAvailability.MISSING -> com.lavacrafter.notes.R.string.task_editor_missing
    TargetAvailability.UNSUPPORTED -> com.lavacrafter.notes.R.string.task_editor_unsupported
})

@Composable
private fun TaskReadingSection(title: String, tag: String, content: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth().testTag(tag)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            content()
        }
    }
}

private val LIBRARY_KINDS = setOf(ObjectKinds.NOTE, ObjectKinds.FOLDER, ObjectKinds.LEGACY_NOTE, ObjectKinds.LEGACY_FOLDER)
