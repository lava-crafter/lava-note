// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lavacrafter.notes.app.AppViewModelFactory
import com.lavacrafter.notes.references.ResolvedTarget
import com.lavacrafter.notes.tasks.*
import com.lavacrafter.notes.tasks.editor.*
import com.lavacrafter.notes.tasks.editor.ui.TaskEditorRoute
import com.lavacrafter.notes.tasks.editor.ui.TaskDetailHost
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.system.WindowExperienceController

@Composable
fun TasksRoute(viewModel: TasksViewModel, factory: AppViewModelFactory, windowClass: LavaWindowClass,
    onBack: () -> Unit, onOpenTarget: suspend (ResolvedTarget) -> Unit, shortcutRequest: Long = 0, shortcutTaskId: String? = null,
    onOpenSettings: (() -> Unit)? = null,
    /**
     * Receives the check to run before another top-level destination is shown, and null once this
     * screen leaves. The check closes an open editor first, as back does, then lets leaving go on.
     */
    onLeaveGuard: (((proceed: () -> Unit) -> Unit)?) -> Unit = {}) {
    val state by viewModel.state.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(shortcutRequest) {
        if (shortcutRequest > 0 && !viewModel.openRecentBoard(shortcutRequest, shortcutTaskId)) android.widget.Toast.makeText(
            context, com.lavacrafter.notes.R.string.task_reminder_task_missing, android.widget.Toast.LENGTH_LONG).show()
    }
    var manage by remember { mutableStateOf(false) }
    var afterClose by remember { mutableStateOf<(() -> Unit)?>(null) }
    val request = state.session.editor
    val editor: TaskEditorViewModel? = request?.let {
        viewModel(key = "task-editor:${it.sessionId}", factory = factory.taskEditorFactory(it))
    }
    if (editor != null && request != null) DisposableEffect(editor) {
        // A dropped request (e.g. a shortcut switching boards) orphans the editor in this route's store.
        onDispose { if (viewModel.state.value.session.editor?.sessionId != request.sessionId) editor.abandon() }
    }
    fun switchEditor(action: () -> Unit) {
        if (editor?.state?.value?.busy == true) return
        if (editor != null) { afterClose = action; editor.requestLeave(EditorAction.Close) } else action()
    }
    val leave by rememberUpdatedState<(() -> Unit) -> Unit> { proceed -> switchEditor(proceed) }
    val currentOnLeaveGuard by rememberUpdatedState(onLeaveGuard)
    DisposableEffect(Unit) {
        currentOnLeaveGuard { proceed -> leave(proceed) }
        onDispose { currentOnLeaveGuard(null) }
    }
    val holder = rememberSaveableStateHolder()
    val owner = LocalLifecycleOwner.current
    val lifecycleState by owner.lifecycle.currentStateFlow.collectAsState()
    LaunchedEffect(state.session.boardId, state.loading, lifecycleState) {
        if (!state.loading && lifecycleState == Lifecycle.State.RESUMED) viewModel.markBoardVisited()
    }
    val activity = LocalActivity.current as? ComponentActivity
    DisposableEffect(activity) {
        val immersive = activity?.let(WindowExperienceController::enterImmersive)
        onDispose { immersive?.restore() }
    }
    DisposableEffect(owner, viewModel) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) viewModel.refresh() }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val browser: @Composable () -> Unit = {
        holder.SaveableStateProvider("task-browser") {
            TasksScreen(
                state,
                windowClass,
                onBack = { switchEditor(onBack) },
                onSelectBoard = { id -> switchEditor { viewModel.selectBoard(id) } },
                onSearch = viewModel::setSearch,
                onTags = viewModel::setRequiredTags,
                onCompleted = viewModel::setCompleted,
                onHighlight = viewModel::setHighlight,
                onView = viewModel::setView,
                onSort = viewModel::setSort,
                onNew = { column -> switchEditor { viewModel.newTask(column) } },
                onEdit = { id -> switchEditor { viewModel.openTask(id) } },
                onManage = { manage = true },
                onDismissError = viewModel::dismissError,
                time = viewModel.repository.time,
                onDrop = viewModel::dropTask,
                onBatch = viewModel::batchTasks, onCreateBoard = viewModel::createBoard,
                onOpenSettings = onOpenSettings,
            )
        }
    }
    val detail: @Composable () -> Unit = {
        if (editor != null && request != null) holder.SaveableStateProvider("task-detail:${request.sessionId}") {
            TaskEditorRoute(editor, windowClass,
                onClose = { viewModel.closeEditor(); val next = afterClose; afterClose = null; next?.invoke() },
                onSaved = { viewModel.refresh() }, onOpenTarget = onOpenTarget)
        }
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        browser()
        if (editor != null) TaskDetailHost(windowClass, { editor.requestLeave(EditorAction.Close) }) { detail() }
    }
    if (manage) TaskManagementDialog(state, viewModel::execute) { manage = false }
}
