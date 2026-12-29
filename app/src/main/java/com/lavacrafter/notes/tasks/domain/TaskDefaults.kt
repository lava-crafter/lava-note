// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.domain

/** Fixed bootstrap IDs. This is only called on database creation / migration, never to fill empty tables. */
object TaskDefaults {
    fun snapshot(): TaskSnapshot {
        val status = TagGroup("status", "status", TagSelection.SINGLE, position = 0)
        val category = TagGroup("category", "category", TagSelection.MULTIPLE, position = 1)
        val statuses = listOf("ideas", "ready", "in progress", "done").mapIndexed { index, name ->
            TaskTag("status-$index", status.id, name, position = index.toLong())
        }
        val categories = listOf("homework", "coding", "math", "physics", "English", "Chemistry", "Music", "Spanish")
            .mapIndexed { index, name -> TaskTag("category-$index", category.id, name, position = (statuses.size + index).toLong()) }
        val board = TaskBoard("global", "All tasks", TaskScopes.tags(status.id))
        return TaskSnapshot(
            roles = TaskRoles(status.id, statuses.last().id, statuses.first().id, board.id),
            groups = listOf(status, category).associateBy { it.id },
            tags = (statuses + categories).associateBy { it.id },
            boards = mapOf(board.id to board),
            configurations = setOf(BoardConfiguration(board.id, board.activeScope)),
            columns = statuses.mapIndexed { index, tag -> TagColumn(board.id, status.id, tag.id, null, index.toLong()) }.toSet(),
        )
    }
}
