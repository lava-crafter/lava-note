package com.lavacrafter.notes.tasks.editor.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.activity.compose.BackHandler
import com.lavacrafter.notes.library.BrowserNote
import com.lavacrafter.notes.library.ui.NoteBrowser
import com.lavacrafter.notes.data.NoteEntity
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import com.lavacrafter.notes.ui.design.component.LavaDialog
import com.lavacrafter.notes.ui.design.component.LavaSegment
import com.lavacrafter.notes.ui.design.component.LavaSegmentedSelector
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.markdown.*
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.editor.*
import java.time.LocalDate
import java.time.LocalTime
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
    onSave: () -> Unit,
    onRequestLeave: (EditorAction) -> Unit,
    onResolveLeave: (LeaveChoice) -> Unit,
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
) {
    var showReloadConfirm by remember { mutableStateOf(false) }
    val session = state.session
    val value = session?.value
    val enabled = !state.loading && !state.busy && value != null
    var descriptionPreview by remember { mutableStateOf(false) }
    var materialsPreview by remember { mutableStateOf(false) }
    var descriptionDoc by remember(value?.description) { mutableStateOf<MarkdownDocument?>(null) }
    var materialsDoc by remember(value?.materials) { mutableStateOf<MarkdownDocument?>(null) }
    LaunchedEffect(value?.description, value?.descriptionFormat, descriptionPreview) {
        descriptionDoc = if (descriptionPreview && value?.descriptionFormat == TextFormat.MARKDOWN) MarkdownEngine.parse(value.description) else null
    }
    LaunchedEffect(value?.materials, value?.materialsFormat, materialsPreview) {
        materialsDoc = if (materialsPreview && value?.materialsFormat == TextFormat.MARKDOWN) MarkdownEngine.parse(value.materials) else null
    }
    val dateText = value?.dueDateInput ?: value?.dueAtUtcMillis?.let { time.dateOf(it).toString() }.orEmpty()
    val clockText = value?.dueTimeInput ?: value?.dueAtUtcMillis?.takeUnless { value.dueDateOnly }?.let { Instant.ofEpochMilli(it).atZone(time.zone()).toLocalTime().toString() }.orEmpty()
    // Save an error marker, not localized text; older saved messages also remain valid markers.
    var dateError by rememberSaveable { mutableStateOf<String?>(null) }
    var pickerRole by remember { mutableStateOf<String?>(null) }
    var replacing by remember { mutableStateOf<EditorLink?>(null) }
    var createRole by remember { mutableStateOf<String?>(null) }
    var newTitle by remember { mutableStateOf("") }
    var folderId by remember { mutableStateOf<Long?>(null) }
    val browserState = rememberSaveableStateHolder()
    val dateDirty = value?.dueDateInput != null || value?.dueTimeInput != null
    val dateInvalid = dateDirty && runCatching {
        if (dateText.isBlank()) require(clockText.isBlank())
        else { LocalDate.parse(dateText.trim()); if (clockText.isNotBlank()) LocalTime.parse(clockText.trim()) }
    }.isFailure
    val requestLeaveSafely = onRequestLeave
    androidx.activity.compose.BackHandler(enabled = !state.busy) { requestLeaveSafely(EditorAction.Close) }
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(com.lavacrafter.notes.R.string.task_editor_title), style = MaterialTheme.typography.headlineSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onRequestLeave(EditorAction.Close) }, enabled = !state.busy) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_close)) }
            Button(onClick = onSave, enabled = enabled && value!!.title.isNotBlank() && !dateInvalid, modifier = Modifier.testTag("task-editor-save")) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_save)) }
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
            OutlinedTextField(value.title, { text -> onEdit { it.copy(title = text) } }, label = { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_title_label)) }, singleLine = true, enabled = enabled, modifier = Modifier.fillMaxWidth().testTag("task-editor-title"))
            Text(stringResource(com.lavacrafter.notes.R.string.task_editor_description), style = MaterialTheme.typography.titleMedium)
            FormatPicker(value.descriptionFormat, { format -> onEdit { it.copy(descriptionFormat = format) } }, enabled)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { OutlinedButton(onClick = { descriptionPreview = false }, modifier = Modifier.testTag("task-editor-source")) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_source)) }; OutlinedButton(onClick = { descriptionPreview = true }, modifier = Modifier.testTag("task-editor-preview")) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_preview)) } }
            if (!descriptionPreview) OutlinedTextField(value.description, { text -> onEdit { it.copy(description = text) } }, label = { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_description_text)) }, enabled = enabled, minLines = 3, modifier = Modifier.fillMaxWidth())
             else if (value.descriptionFormat == TextFormat.MARKDOWN) descriptionDoc?.let { MarkdownContent(it, { requestLeaveSafely(EditorAction.OpenWebLink(it)) }, Modifier.fillMaxWidth()) } else PlainTextContent(value.description, { requestLeaveSafely(EditorAction.OpenWebLink(it)) }, Modifier.fillMaxWidth())
            Text(stringResource(com.lavacrafter.notes.R.string.task_editor_materials), style = MaterialTheme.typography.titleMedium)
            FormatPicker(value.materialsFormat, { format -> onEdit { it.copy(materialsFormat = format) } }, enabled)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { OutlinedButton(onClick = { materialsPreview = false }) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_source)) }; OutlinedButton(onClick = { materialsPreview = true }) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_preview)) } }
            if (!materialsPreview) OutlinedTextField(value.materials, { text -> onEdit { it.copy(materials = text) } }, label = { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_materials_text)) }, enabled = enabled, minLines = 3, modifier = Modifier.fillMaxWidth())
            else if (value.materialsFormat == TextFormat.MARKDOWN) materialsDoc?.let { MarkdownContent(it, { requestLeaveSafely(EditorAction.OpenWebLink(it)) }, Modifier.fillMaxWidth()) } else PlainTextContent(value.materials, { requestLeaveSafely(EditorAction.OpenWebLink(it)) }, Modifier.fillMaxWidth())
            Text(stringResource(com.lavacrafter.notes.R.string.task_editor_due), style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(dateText, { text -> onEdit { it.copy(dueDateInput = text, dueTimeInput = clockText) }; dateError = null }, label = { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_date)) }, enabled = enabled, isError = dateInvalid, modifier = Modifier.fillMaxWidth().testTag("task-editor-date"))
            OutlinedTextField(clockText, { text -> onEdit { it.copy(dueDateInput = dateText, dueTimeInput = text) }; dateError = null }, label = { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_time)) }, enabled = enabled, isError = dateInvalid, modifier = Modifier.fillMaxWidth().testTag("task-editor-time"))
            dateError?.let { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_invalid_date), color = MaterialTheme.colorScheme.error) }
            if (dateInvalid && dateError == null) Text(stringResource(com.lavacrafter.notes.R.string.task_editor_invalid_date), color = MaterialTheme.colorScheme.error)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = enabled, onClick = {
                    try { val date = LocalDate.parse(dateText.trim()); val clock = clockText.trim().takeIf(String::isNotBlank)?.let(LocalTime::parse); onEdit { it.copy(dueAtUtcMillis = time.input(date, clock), dueDateOnly = clock == null, dueDateInput = null, dueTimeInput = null) }; dateError = null }
                    catch (_: Exception) { dateError = "invalid-date" }
                }) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_apply_date)) }
                OutlinedButton(enabled = enabled, onClick = { dateError = null; onEdit { it.copy(dueAtUtcMillis = null, dueDateOnly = false, dueDateInput = null, dueTimeInput = null) } }) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_clear)) }
            }
            if (state.snapshot != null) state.snapshot.groups.values.forEach { group ->
                Text(group.name, style = MaterialTheme.typography.titleSmall)
                state.snapshot.tags.values.filter { it.groupId == group.id }.forEach { tag ->
                val checked = tag.id in value.tagIds
                val locked = !checked && !tag.enabled
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(checked, { selected -> onEdit { v ->
                 val ids = if (!selected) v.tagIds - tag.id else if (group.selection == TagSelection.SINGLE)
                            v.tagIds - state.snapshot.tags.values.filter { it.groupId == tag.groupId }.map { it.id }.toSet() + tag.id
                        else v.tagIds + tag.id
                        v.copy(tagIds = ids)
                    } }, enabled = enabled && !locked)
                    Text(tag.name + if (!tag.enabled && checked) " (${stringResource(com.lavacrafter.notes.R.string.task_editor_existing_disabled)})" else if (!tag.enabled) " (${stringResource(com.lavacrafter.notes.R.string.task_editor_disabled)})" else "")
                }
                }
            }
             LinkSection(TaskLinkRoles.DESCRIPTION, state, presentations, enabled, { requestLeaveSafely(EditorAction.OpenTarget(it)) },
                onPick = { pickerRole = TaskLinkRoles.DESCRIPTION; replacing = it }, onRemove = onRemoveLink, onCreate = { createRole = TaskLinkRoles.DESCRIPTION })
             LinkSection(TaskLinkRoles.MATERIAL, state, presentations, enabled, { requestLeaveSafely(EditorAction.OpenTarget(it)) },
                onPick = { pickerRole = TaskLinkRoles.MATERIAL; replacing = it }, onRemove = onRemoveLink, onCreate = { createRole = TaskLinkRoles.MATERIAL })
            if (pickerRole != null) AlertDialog(onDismissRequest = { pickerRole = null }, title = { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_choose_target)) },
                text = {
                    val role = pickerRole!!
                    val supported = choices.filter { it.availability == TargetAvailability.ACTIVE && linkPolicy.supports(role, it.identity.kind) }
                    val metadata = notes.associateBy { it.id.toString() }
                    Column(Modifier.height((LocalConfiguration.current.screenHeightDp * 0.6f).dp)) {
                        browserState.SaveableStateProvider("link-$role") {
                            NoteBrowser(
                                folders = folders,
                                notes = supported.filter { it.identity.kind == ObjectKinds.NOTE }.map { BrowserNote(it.identity.id, presentations.present(it).label, metadata[it.identity.id]?.folderId) },
                                onNoteSelected = { id -> onAddTarget(ObjectIdentity(ObjectKinds.NOTE, id), role, replacing); pickerRole = null },
                                recentNoteIds = recentNoteIds,
                                modifier = Modifier.weight(1f),
                                onFolderSelected = if (!linkPolicy.supports(role, ObjectKinds.FOLDER)) null else { id ->
                                    supported.firstOrNull { it.identity == ObjectIdentity(ObjectKinds.FOLDER, id.toString()) }?.let {
                                        onAddTarget(it.identity, role, replacing); pickerRole = null
                                    }
                                },
                            )
                        }
                        supported.filter { it.identity.kind !in setOf(ObjectKinds.NOTE, ObjectKinds.FOLDER) }.forEach { target ->
                            TextButton(onClick = { onAddTarget(target.identity, role, replacing); pickerRole = null }) { Text(presentations.present(target).label) }
                        }
                    }
                },
                confirmButton = { OutlinedButton(onClick = { pickerRole = null }) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_cancel)) } })
            createRole?.let { role -> AlertDialog(onDismissRequest = { createRole = null; newTitle = "" }, title = { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_create_note)) }, text = {
                val focusManager = LocalFocusManager.current
                val keyboard = LocalSoftwareKeyboardController.current
                Column(Modifier.height((LocalConfiguration.current.screenHeightDp * 0.6f).dp)) {
                    OutlinedTextField(newTitle, { newTitle = it }, label = { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_note_title)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus(); keyboard?.hide() }))
                    browserState.SaveableStateProvider("create-folder") {
                        NoteBrowser(folders = folders, notes = emptyList(), onNoteSelected = {},
                            foldersOnly = true, selectedFolderId = folderId, onFolderSelected = { folderId = it },
                            modifier = Modifier.weight(1f))
                    }
                }
            }, confirmButton = { Button(enabled = enabled && newTitle.isNotBlank(), onClick = { onCreateLinkedNote(newTitle, folderId, role); createRole = null; newTitle = "" }) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_create)) } }, dismissButton = { Button(onClick = { createRole = null; newTitle = "" }) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_cancel)) } })
            }
        }
        extensionContent()
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    }
    state.pendingAction?.let { AlertDialog(onDismissRequest = { onResolveLeave(LeaveChoice.STAY) }, title = { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_leave_title)) }, text = { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_leave_message)) },
        confirmButton = { Button(enabled = !state.busy, onClick = { onResolveLeave(LeaveChoice.SAVE) }, modifier = Modifier.testTag("task-editor-leave-save")) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_leave_save)) } },
        dismissButton = { Row { OutlinedButton(enabled = !state.busy, onClick = { onResolveLeave(LeaveChoice.DISCARD) }, modifier = Modifier.testTag("task-editor-leave-discard")) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_leave_discard)) }; OutlinedButton(onClick = { onResolveLeave(LeaveChoice.STAY) }, modifier = Modifier.testTag("task-editor-leave-stay")) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_leave_stay)) } } }) }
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

@Composable private fun FormatPicker(format: TextFormat, set: (TextFormat) -> Unit, enabled: Boolean) {
    LavaSegmentedSelector(
        options = listOf(
            LavaSegment(TextFormat.PLAIN, stringResource(com.lavacrafter.notes.R.string.task_editor_plain), enabled = enabled),
            LavaSegment(TextFormat.MARKDOWN, stringResource(com.lavacrafter.notes.R.string.task_editor_markdown), enabled = enabled),
        ),
        selected = format,
        onSelectionChange = set,
        modifier = Modifier.fillMaxWidth(),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun LinkSection(role: String, state: TaskEditorUiState, presentations: TargetPresentations, enabled: Boolean, onOpen: (EditorLink) -> Unit, onPick: (EditorLink?) -> Unit, onRemove: (EditorLink) -> Unit, onCreate: () -> Unit) {
    Text(stringResource(if (role == TaskLinkRoles.DESCRIPTION) com.lavacrafter.notes.R.string.task_editor_description_link else com.lavacrafter.notes.R.string.task_editor_materials), style = MaterialTheme.typography.titleMedium)
    state.resolvedLinks.filter { it.link.role == role }.forEach { resolved ->
        val p = presentations.present(resolved.target)
        val inactive = resolved.link.invalidated || p.availability != TargetAvailability.ACTIVE
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("${p.label} · ${p.kindLabel}" + if (inactive) " · ${availabilityLabel(p.availability)}" else "")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!inactive) OutlinedButton(onClick = { onOpen(resolved.link) }) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_open)) }
                else Text(stringResource(com.lavacrafter.notes.R.string.task_editor_unavailable), color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(enabled = enabled, onClick = { onRemove(resolved.link) }) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_remove)) }
                if (inactive) OutlinedButton(enabled = enabled, onClick = { onPick(resolved.link) }) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_reconnect)) }
            }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { OutlinedButton(enabled = enabled, onClick = { onPick(null) }, modifier = Modifier.testTag("task-editor-add-$role")) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_add_target)) }; OutlinedButton(enabled = enabled, onClick = onCreate, modifier = Modifier.testTag("task-editor-create-$role")) { Text(stringResource(com.lavacrafter.notes.R.string.task_editor_create_note)) } }
}

@Composable private fun availabilityLabel(value: TargetAvailability): String = stringResource(when (value) {
    TargetAvailability.ACTIVE -> com.lavacrafter.notes.R.string.task_editor_active
    TargetAvailability.IN_TRASH -> com.lavacrafter.notes.R.string.task_editor_in_trash
    TargetAvailability.MISSING -> com.lavacrafter.notes.R.string.task_editor_missing
    TargetAvailability.UNSUPPORTED -> com.lavacrafter.notes.R.string.task_editor_unsupported
})
