package com.lavacrafter.notes.tasks.sidebar

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.CreationExtras
import com.lavacrafter.notes.app.AppViewModelFactory
import com.lavacrafter.notes.references.ResolvedTarget
import com.lavacrafter.notes.tasks.TaskEditorRequest
import com.lavacrafter.notes.tasks.editor.EditorAction
import com.lavacrafter.notes.tasks.editor.TaskEditorViewModel
import com.lavacrafter.notes.tasks.editor.ui.TaskEditorRoute
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass

/** Shared explicit-save editor above the workspace; never a workspace task pane. */
@Composable
internal fun WorkspaceTaskEditor(
    request: TaskEditorRequest,
    factory: AppViewModelFactory,
    windowClass: LavaWindowClass,
    onClose: () -> Unit,
    onOpenTarget: suspend (ResolvedTarget) -> Unit,
) {
    val parent = LocalViewModelStoreOwner.current
    val extras = (parent as? HasDefaultViewModelProviderFactory)?.defaultViewModelCreationExtras ?: CreationExtras.Empty
    val owner = remember(request.sessionId) { object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() } }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
    // Keep saved-state ownership in the workspace entry, but release this editor's snapshot
    // and coroutines as soon as its modal session closes (rather than after the workspace).
    val editor: TaskEditorViewModel = viewModel(viewModelStoreOwner = owner, extras = extras,
        key = "workspace-task-editor:${request.sessionId}", factory = factory.taskEditorFactory(request))
    Dialog(onDismissRequest = { editor.requestLeave(EditorAction.Close) },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            val sideDetail = windowClass.width == LavaWindowWidthClass.EXPANDED && maxWidth >= 960.dp
            Surface(modifier = Modifier.align(if (sideDetail) Alignment.CenterEnd else Alignment.Center)
                .width(if (sideDetail) 640.dp else maxWidth).fillMaxHeight(), color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                TaskEditorRoute(editor, windowClass, onClose = onClose, onSaved = {}, onOpenTarget = {
                    onOpenTarget(it)
                    // Opening a material already passed the shared Save / Discard / Stay guard.
                    onClose()
                })
            }
        }
    }
}
