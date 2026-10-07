package com.lavacrafter.notes.tasks

import androidx.lifecycle.ViewModel
import com.lavacrafter.notes.tasks.domain.TaskRepository

/** Phase 1 dependency entry point. UI/session state is introduced with the task routes, not here. */
class TasksViewModel(val repository: TaskRepository) : ViewModel()
