// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.sidebar

import androidx.compose.runtime.*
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
import com.lavacrafter.notes.tasks.editor.ui.TaskDetailHost
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass

/** Shared task editor above the workspace; never a workspace task pane. */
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
    TaskDetailHost(windowClass, { editor.requestLeave(EditorAction.Close) }, hideSystemBars = true) {
        TaskEditorRoute(editor, windowClass, onClose = onClose, onSaved = {}, onOpenTarget = {
            onOpenTarget(it)
            onClose()
        })
    }
}
