// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.sidebar

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lavacrafter.notes.R
import com.lavacrafter.notes.app.AppViewModelFactory
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.TaskEditorRequest
import com.lavacrafter.notes.tasks.domain.TaskBoard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID
import com.lavacrafter.notes.library.NaturalNameOrder

/** Composed through the existing focused PaneId registration, with no global sidebar state. */
@Composable
internal fun TaskSidebarRoute(
    noteId: Long,
    factory: AppViewModelFactory,
    onEditor: (TaskEditorRequest) -> Unit,
    onOpenTarget: suspend (ObjectReference) -> Unit,
) {
    val store = remember { ViewModelStore() }
    val vm = remember(store, factory) { ViewModelProvider(store, factory)[TaskSidebarViewModel::class.java] }
    DisposableEffect(store) { onDispose { store.clear() } }
    val state by vm.state.collectAsState()
    val scope = rememberCoroutineScope()
    val openWebLink = rememberSidebarWebOpener()
    val operationFailed = stringResource(R.string.task_sidebar_error)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var mode by rememberSaveable { mutableStateOf(TaskSidebarMode.RELATED) }
    var includeCompleted by rememberSaveable { mutableStateOf(false) }
    var boards by remember { mutableStateOf<List<TaskBoard>?>(null) }
    var chosenBoard by remember { mutableStateOf<String?>(null) }
    var prefillTarget by remember { mutableStateOf<ObjectIdentity?>(null) }
    var localError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(vm, noteId) { vm.bindNote(noteId); vm.setMode(mode); vm.setIncludeCompleted(includeCompleted) }
    DisposableEffect(lifecycle, vm) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) vm.refresh() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    // Never display a previous document while the new identity is being bound.
    val visibleState = if (state.noteId == noteId) state else TaskSidebarState(noteId = noteId, loading = true)
    TaskSidebarScreen(visibleState.copy(error = localError ?: visibleState.error), vm.repository.time, factory.targetPresentations,
        onMode = { mode = it; vm.setMode(it) }, onIncludeCompleted = { includeCompleted = it; vm.setIncludeCompleted(it) },
        onOpen = { onEditor(TaskEditorRequest(UUID.randomUUID().toString(), taskId = it)) },
        onComplete = vm::complete, onReopen = vm::reopen,
        onNew = { scope.launch {
            try {
                val snapshot = vm.repository.snapshot()
                prefillTarget = requireNotNull(vm.identityOf(noteId)) { operationFailed }
                chosenBoard = snapshot.roles.globalBoardId
                boards = snapshot.boards.values.sortedWith(compareBy(NaturalNameOrder) { it.name })
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { localError = failure.message ?: operationFailed }
        } },
        onExpand = vm::setExpanded,
        onOpenTarget = { ref -> scope.launch {
            try {
                val current = vm.repository.snapshot().references.firstOrNull { it.id == ref.id }
                require(current == ref && !current.invalidated) { "Reference has changed or is unavailable" }
                onOpenTarget(current)
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { localError = failure.message ?: operationFailed }
        } },
        onDismissError = { localError = null; vm.dismissError() },
        onWebLink = { url ->
            openWebLink(url).onFailure { localError = it.message ?: operationFailed }
        })
    boards?.let { choices ->
        AlertDialog(onDismissRequest = { boards = null }, title = { Text(stringResource(R.string.task_sidebar_board_choice)) },
            text = { Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.task_sidebar_board_hint))
                choices.forEach { board -> Row {
                    RadioButton(board.id == chosenBoard, onClick = { chosenBoard = board.id })
                    TextButton(onClick = { chosenBoard = board.id }) { Text(board.name) }
                } }
            } },
            confirmButton = { TextButton(onClick = {
                onEditor(TaskEditorRequest(UUID.randomUUID().toString(), boardId = chosenBoard,
                    prefillTarget = prefillTarget))
                boards = null
            }, enabled = chosenBoard != null, modifier = Modifier.testTag("task-sidebar-create")) { Text(stringResource(R.string.task_editor_create)) } },
            dismissButton = { TextButton(onClick = { boards = null }) { Text(stringResource(R.string.task_editor_cancel)) } })
    }
}
