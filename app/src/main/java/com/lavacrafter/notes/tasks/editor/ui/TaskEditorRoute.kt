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
    onLeaveCancelled: () -> Unit = {},
) {
    val state by viewModel.state.collectAsState()
    val choices by viewModel.choices.collectAsState()
    val folders by viewModel.folders.collectAsState()
    val notes by viewModel.notes.collectAsState()
    val recentNoteIds by viewModel.recentNoteIds.collectAsState()
    val context = LocalContext.current
    val currentOnClose by rememberUpdatedState(onClose)
    val currentOnSaved by rememberUpdatedState(onSaved)
    val currentOnOpenTarget by rememberUpdatedState(onOpenTarget)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    DisposableEffect(lifecycle, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) scope.launch { viewModel.flushDraft() }
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refresh()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is TaskEditorEvent.Saved -> currentOnSaved(event.taskId)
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
            onEdit = viewModel::edit, onSave = viewModel::save,
             onRequestLeave = viewModel::requestLeave, onResolveLeave = { choice ->
                 if (choice == LeaveChoice.STAY) onLeaveCancelled()
                 viewModel.resolveLeave(choice)
             },
            onReloadLatest = viewModel::reloadLatest, onDismissError = viewModel::dismissError,
            onAddTarget = { identity, role, replacing -> viewModel.addTarget(identity, role, replacing) },
            onRemoveLink = viewModel::removeLink,
            onCreateLinkedNote = viewModel::createLinkedNote,
            linkPolicy = viewModel.linkPolicy,
            notes = notes, recentNoteIds = recentNoteIds,
            modifier = Modifier.widthIn(max = max).fillMaxWidth())
    }
}
