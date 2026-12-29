// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import com.lavacrafter.notes.references.ObjectIdentity
import com.lavacrafter.notes.references.ObjectKinds
import com.lavacrafter.notes.references.ObjectReference
import com.lavacrafter.notes.tasks.domain.*
import java.time.Instant

/** Large, deterministic domain-only task graph for device and backup automation. */
public object TaskScaleFixture {
    private const val DAY = 86_400_000L
    private val epoch = Instant.parse("2026-10-12T12:00:00Z").toEpochMilli()

    public fun snapshot(noteUuid: String? = null, folderUuid: String? = null, epochMillis: Long = epoch): TaskSnapshot {
        val base = TaskDefaults.snapshot()
        // The first ones take the place of the default categories, which come last.
        val firstPosition = base.tags.getValue("category-0").position
        val categories = (0 until 96).map { i ->
            TaskTag("category-$i", "category", "Category ${i.toString().padStart(2, '0')}", enabled = i % 17 != 0, position = firstPosition + i)
        }
        val boards = (0 until 19).associate { i ->
            val id = "scale-board-${i + 1}"
            id to TaskBoard(id, "Scale board ${i + 1}", when (i % 3) { 0 -> TaskScopes.tags("category"); 1 -> TaskScopes.DATES; else -> TaskScopes.tags("status") }, TaskSort.values()[i % TaskSort.values().size])
        } + ("global" to base.boards.getValue("global"))
        val tags = base.tags + categories.associateBy { it.id }
        val configurations = boards.values.flatMap { b ->
            val scopes = setOf(b.activeScope, TaskScopes.tags("status"), TaskScopes.tags("category"), TaskScopes.DATES)
            scopes.map { BoardConfiguration(b.id, it, if (it.startsWith("tags:")) TaskScopes.tag(if (it == TaskScopes.tags("status")) "status-0" else "category-0") else TaskScopes.UNDATED) }
        }.toSet()
        val columns = configurations.flatMap { c ->
            val group = TaskScopes.group(c.scope) ?: return@flatMap emptyList()
            tags.values.filter { it.groupId == group && (it.enabled || it.id == "category-0") }.mapIndexed { index, tag -> TagColumn(c.boardId, group, tag.id, null, index.toLong()) }
        }.toSet()
        val tasks = (0 until 1000).associate { i ->
            val id = "scale-task-${(i + 1).toString().padStart(4, '0')}"
            id to TaskRecord(id, "Scale task ${i + 1}", epochMillis - (1000 - i) * 1000L, epochMillis - i * 500L,
                description = if (i % 10 == 0) "needle searchable fixture" else "Fixture description $i",
                materials = if (i % 7 == 0) "Fixture material $i" else "",
                dueAtUtcMillis = when (i % 4) { 0 -> null; 1 -> epochMillis - DAY; 2 -> epochMillis; else -> epochMillis + DAY },
                dueDateOnly = i % 2 == 0 && i % 4 != 0,
                deletedAtUtcMillis = if ((i + 1) % 97 == 0) epochMillis else null,
                hasCompletionHistory = i % 5 == 0,
                previousStatusTagId = if (i % 10 == 0) "status-${i % 3}" else null)
        }
        val assignments = buildSet {
            tasks.keys.forEachIndexed { i, id ->
                add(TaskTagAssignment(id, "status-${i % 4}"))
                add(TaskTagAssignment(id, "category-${i % 96}"))
                add(TaskTagAssignment(id, "category-${(i + 1) % 96}"))
                if (i % 17 == 0) add(TaskTagAssignment(id, "category-17"))
            }
        }
        val memberships = buildSet {
            tasks.keys.forEachIndexed { i, id ->
                add(BoardMembership("global", id))
                if (i % 3 == 0) add(BoardMembership("scale-board-${i % 19 + 1}", id))
                if (i % 11 == 0) add(BoardMembership("scale-board-${(i + 1) % 19 + 1}", id))
            }
        }
        val orders = buildSet {
            boards.values.forEach { board ->
                val scope = board.activeScope
                tasks.keys.forEachIndexed { i, id -> if (i % 13 == 0) add(TaskOrder(board.id, scope, if (scope == TaskScopes.DATES) TaskScopes.UNDATED else TaskScopes.FALLBACK, id, i.toLong())) }
            }
        }
        val references = buildSet {
            tasks.keys.forEachIndexed { i, id ->
                val source = ObjectIdentity(ObjectKinds.TASK, id)
                if (noteUuid != null && (i == 1 || i % 10 == 0)) {
                    val target = ObjectIdentity(ObjectKinds.NOTE, noteUuid)
                    add(ObjectReference("scale-ref-note-description-$i", source, target, TaskLinkRoles.DESCRIPTION))
                    if (i == 1) add(ObjectReference("scale-ref-note-material-$i", source, target, TaskLinkRoles.MATERIAL))
                }
                if (folderUuid != null && (i == 1 || i % 8 == 0)) {
                    add(ObjectReference("scale-ref-folder-$i", source,
                        ObjectIdentity(ObjectKinds.FOLDER, folderUuid), TaskLinkRoles.MATERIAL))
                }
            }
        }
        return TaskSnapshot(base.roles, tasks, base.groups + ("category" to base.groups.getValue("category").copy(name = "Categories")), tags, boards,
            configurations, columns, assignments, memberships, orders, references)
    }
}
