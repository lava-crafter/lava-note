package com.lavacrafter.notes.tasks.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalDivider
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
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import com.lavacrafter.notes.ui.system.WindowExperienceController

@Composable
fun TasksRoute(viewModel: TasksViewModel, factory: AppViewModelFactory, windowClass: LavaWindowClass,
    onBack: () -> Unit, onOpenTarget: suspend (ResolvedTarget) -> Unit) {
    val state by viewModel.state.collectAsState()
    var manage by remember { mutableStateOf(false) }
    var afterClose by remember { mutableStateOf<(() -> Unit)?>(null) }
    val request = state.session.editor
    val editor: TaskEditorViewModel? = request?.let {
        viewModel(key = "task-editor:${it.sessionId}", factory = factory.taskEditorFactory(it))
    }
    fun switchEditor(action: () -> Unit) {
        if (editor?.state?.value?.busy == true) return
        if (editor != null) { afterClose = action; editor.requestLeave(EditorAction.Close) } else action()
    }
    val holder = rememberSaveableStateHolder()
    val owner = LocalLifecycleOwner.current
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
            TasksScreen(state, windowClass,
                onBack = { switchEditor(onBack) }, onSelectBoard = viewModel::selectBoard,
                onSearch = viewModel::setSearch, onTags = viewModel::setRequiredTags, onCompleted = viewModel::setCompleted,
                onHighlight = viewModel::setHighlight, onView = viewModel::setView, onSort = viewModel::setSort,
                onNew = { column -> switchEditor { viewModel.newTask(column) } }, onEdit = { id -> switchEditor { viewModel.openTask(id) } },
                onComplete = viewModel::complete, onReopen = viewModel::reopen, onCopy = viewModel::copyTask,
                onDelete = viewModel::deleteTask, onRestore = viewModel::restoreTask,
                onPermanentDelete = viewModel::permanentlyDeleteTask, onManage = { manage = true },
                onDismissError = viewModel::dismissError, time = viewModel.repository.time,
                onDrop = viewModel::dropTask, onBatch = viewModel::batchTasks)
        }
    }
    val detail: @Composable () -> Unit = {
        if (editor != null && request != null) holder.SaveableStateProvider("task-detail:${request.sessionId}") {
            TaskEditorRoute(editor, windowClass,
                onClose = { viewModel.closeEditor(); val next = afterClose; afterClose = null; next?.invoke() },
                onSaved = { viewModel.refresh() }, onOpenTarget = onOpenTarget,
                onLeaveCancelled = { afterClose = null })
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        val availableWidth = maxWidth
        if (editor == null) browser()
        else if (windowClass.width == LavaWindowWidthClass.EXPANDED && maxWidth >= 960.dp) {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) { browser() }; VerticalDivider()
                Box(Modifier.width((availableWidth * .46f).coerceIn(420.dp, 640.dp))) { detail() }
            }
        } else detail()
    }
    if (manage) TaskManagementDialog(state, viewModel::execute) { manage = false }
}
