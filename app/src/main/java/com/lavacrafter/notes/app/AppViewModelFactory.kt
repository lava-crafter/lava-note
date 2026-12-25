// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.distinctUntilChanged
import com.lavacrafter.notes.tasks.editor.*
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.BackupViewModel
import com.lavacrafter.notes.LibraryViewModel
import com.lavacrafter.notes.SettingsViewModel
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.data.backup.NoteLibraryBackupService
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import com.lavacrafter.notes.workspace.WorkspaceRepository
import com.lavacrafter.notes.workspace.library.WorkspaceLibraryViewModel

class AppViewModelFactory(
    private val libraryRepository: LibraryRepository,
    private val noteDao: NoteDao,
    private val appPreferences: AppPreferences,
    private val backupService: NoteLibraryBackupService,
    private val workspaceRepository: WorkspaceRepository,
    private val mathPageStateStore: com.lavacrafter.notes.data.MathPageStateStore,
    private val taskRepository: com.lavacrafter.notes.tasks.domain.TaskRepository,
    private val taskViewPreferences: com.lavacrafter.notes.tasks.TaskViewPreferenceStore,
    private val taskTimeSignals: kotlinx.coroutines.flow.Flow<Unit>,
    private val taskDraftStore: TaskDraftStore,
    private val targetResolvers: TargetResolvers,
    private val targetChoiceSources: List<TargetChoiceSource>,
    private val importingNoteIds: kotlinx.coroutines.flow.Flow<Set<Long>>,
    val targetPresentations: TargetPresentations,
    private val onDocumentUnloaded: (noteId: Long, saved: suspend () -> Unit) -> Unit = { _, _ -> },
) : ViewModelProvider.Factory {
    private fun editor(handle: SavedStateHandle) = TaskEditorViewModel(taskRepository, taskDraftStore, libraryRepository,
        targetResolvers, handle, targetChoiceSources, targetPresentations, appPreferences.recentOpenedNoteIds,
        appPreferences.taskDueReminderLeadMinutes)

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T =
        if (modelClass.isAssignableFrom(TaskEditorViewModel::class.java)) editor(extras.createSavedStateHandle()) as T
        else if (modelClass.isAssignableFrom(com.lavacrafter.notes.tasks.TasksViewModel::class.java))
            com.lavacrafter.notes.tasks.TasksViewModel(taskRepository, taskViewPreferences, extras.createSavedStateHandle(), taskTimeSignals) as T
        else create(modelClass)

    /** Creates the [LibraryViewModel] of a library screen that starts at [root]. */
    internal fun libraryFactory(root: com.lavacrafter.notes.library.LibraryRoot): ViewModelProvider.Factory =
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(LibraryViewModel::class.java)) { "Unknown ViewModel class: ${modelClass.name}" }
                return LibraryViewModel(libraryRepository, appPreferences, root) as T
            }
        }

    fun taskSnapshots(): kotlinx.coroutines.flow.Flow<com.lavacrafter.notes.tasks.domain.TaskSnapshot> = taskRepository.observe()

    fun taskEditorFactory(request: com.lavacrafter.notes.tasks.TaskEditorRequest): ViewModelProvider.Factory = TaskEditorFactory(request)

    private inner class TaskEditorFactory(
        private val request: com.lavacrafter.notes.tasks.TaskEditorRequest,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
            val handle = extras.createSavedStateHandle()
            if (!handle.contains("editor.sessionId")) {
                handle["editor.sessionId"] = request.sessionId
                handle["taskId"] = request.taskId
                handle["boardId"] = request.boardId
                handle["columnKey"] = request.columnKey
                handle["prefillTargetKind"] = request.prefillTarget?.kind
                handle["prefillTargetId"] = request.prefillTarget?.id
            }
            return editor(handle) as T
        }
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = when {
        modelClass.isAssignableFrom(com.lavacrafter.notes.tasks.sidebar.TaskSidebarViewModel::class.java) ->
            com.lavacrafter.notes.tasks.sidebar.TaskSidebarViewModel(taskRepository, taskRepository, targetResolvers,
                libraryRepository::noteIdentity,
                merge(taskTimeSignals, targetChoices(targetChoiceSources).distinctUntilChanged().map { Unit })) as T
        modelClass.isAssignableFrom(TaskEditorViewModel::class.java) -> editor(SavedStateHandle()) as T
        modelClass.isAssignableFrom(com.lavacrafter.notes.tasks.TasksViewModel::class.java) ->
            com.lavacrafter.notes.tasks.TasksViewModel(taskRepository, taskViewPreferences, timeSignals = taskTimeSignals) as T
        modelClass.isAssignableFrom(LibraryViewModel::class.java) ->
            LibraryViewModel(libraryRepository, appPreferences) as T
        modelClass.isAssignableFrom(WorkspaceLibraryViewModel::class.java) ->
            WorkspaceLibraryViewModel(libraryRepository, importingNoteIds) as T
        modelClass.isAssignableFrom(SettingsViewModel::class.java) ->
            SettingsViewModel(appPreferences) as T
        modelClass.isAssignableFrom(BackupViewModel::class.java) ->
            BackupViewModel(backupService) as T
        modelClass.isAssignableFrom(WorkspaceViewModel::class.java) ->
            WorkspaceViewModel(
                noteDao, appPreferences, workspaceRepository, mathPageStateStore, onDocumentUnloaded,
                renameNote = libraryRepository::renameNote,
            ) { noteId, title ->
                libraryRepository.copyNoteAs(noteId, title)
            } as T
        else -> error("Unknown ViewModel class: ${modelClass.name}")
    }
}
