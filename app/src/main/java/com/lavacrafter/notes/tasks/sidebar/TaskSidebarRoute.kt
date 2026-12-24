// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.sidebar

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import com.lavacrafter.notes.R
import com.lavacrafter.notes.app.AppViewModelFactory
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.TaskEditorRequest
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
    val boards by remember(vm) {
        vm.repository.observe().map { snapshot -> snapshot.boards.values.sortedWith(compareBy(NaturalNameOrder) { it.name }) }.catch { }
    }.collectAsState(emptyList())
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
        onNew = { boardId -> scope.launch {
            try {
                val target = requireNotNull(vm.identityOf(noteId)) { operationFailed }
                val board = boardId ?: vm.repository.snapshot().roles.globalBoardId
                onEditor(TaskEditorRequest(UUID.randomUUID().toString(), boardId = board, prefillTarget = target))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { localError = failure.message ?: operationFailed }
        } },
        boards = boards,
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
}
