// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.sidebar

import com.lavacrafter.notes.references.ObjectReference
import com.lavacrafter.notes.references.ResolvedTarget
import com.lavacrafter.notes.tasks.domain.TaskBoard
import com.lavacrafter.notes.tasks.domain.TaskRecord
import com.lavacrafter.notes.tasks.domain.TaskTag

enum class TaskSidebarMode { RELATED, REMAINING }

data class TaskSidebarTarget(val reference: ObjectReference, val target: ResolvedTarget)
data class TaskSidebarEntry(
    val task: TaskRecord,
    val completed: Boolean,
    val tags: List<TaskTag>,
    val boards: List<TaskBoard>,
    val roles: Set<String>,
    val otherTargets: List<TaskSidebarTarget>,
    val materialCount: Int = 0,
)
data class TaskSidebarState(
    val noteId: Long? = null,
    val mode: TaskSidebarMode = TaskSidebarMode.RELATED,
    val includeCompleted: Boolean = false,
    val entries: List<TaskSidebarEntry> = emptyList(),
    val loading: Boolean = false,
    val busy: Set<String> = emptySet(),
    val error: String? = null,
    val expandedTaskIds: Set<String> = emptySet(),
)
