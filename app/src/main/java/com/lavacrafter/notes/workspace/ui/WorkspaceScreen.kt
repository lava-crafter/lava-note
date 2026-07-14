package com.lavacrafter.notes.workspace.ui

import androidx.compose.runtime.Composable
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import com.lavacrafter.notes.workspace.library.WorkspaceLibraryViewModel

/** Compatibility entry point for callers that still use the old screen name. */
@Composable
fun WorkspaceScreen(
    workspaceViewModel: WorkspaceViewModel,
    strokeManager: StrokeManager,
    contentRepository: DocumentSource,
    appPreferences: AppPreferences,
    noteDao: NoteDao,
    onPreviewPathUpdated: (Long, String?) -> Unit,
    onWorkspaceEmpty: () -> Unit,
    libraryViewModel: WorkspaceLibraryViewModel,
) = WorkspaceRoute(
    workspaceViewModel, strokeManager, contentRepository, appPreferences, noteDao,
    onPreviewPathUpdated, onWorkspaceEmpty, libraryViewModel,
)
