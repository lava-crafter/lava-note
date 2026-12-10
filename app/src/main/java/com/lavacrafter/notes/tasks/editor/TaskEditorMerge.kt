// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.editor

import com.lavacrafter.notes.tasks.domain.TaskSnapshot

/** Pure field-wise three-way merge. Tags are fields per group; associations are fields per role. */
object TaskEditorMerge {
    data class Result(val value: TaskEditValues, val conflicts: Set<String>)
    fun merge(base: TaskEditValues, draft: TaskEditValues, current: TaskEditValues, snapshot: TaskSnapshot): Result {
        val conflicts = linkedSetOf<String>()
        fun <T> field(key: String, before: T, edited: T, latest: T): T {
            if (before == edited) return latest
            if (latest != before && latest != edited) conflicts += key
            return edited
        }
        val groups = snapshot.groups.keys + (base.tagIds + draft.tagIds).filter { it !in snapshot.tags }.map { "missing:$it" }
        fun tags(value: TaskEditValues, group: String) = value.tagIds.filterTo(linkedSetOf()) {
            (snapshot.tags[it]?.groupId ?: "missing:$it") == group
        }
        val tags = groups.flatMap { field("tags:$it", tags(base, it), tags(draft, it), tags(current, it)) }.toSet()
        val roles = (base.links + draft.links + current.links).map { it.role }.toSet()
        val links = roles.flatMap { role -> field("links:$role", base.links.filter { it.role == role }.toSet(),
            draft.links.filter { it.role == role }.toSet(), current.links.filter { it.role == role }.toSet()) }
        val due = field("due", base.dueAtUtcMillis to base.dueDateOnly, draft.dueAtUtcMillis to draft.dueDateOnly,
            current.dueAtUtcMillis to current.dueDateOnly)
        return Result(TaskEditValues(
            field("title", base.title, draft.title, current.title),
            field("description", base.description, draft.description, current.description),
            com.lavacrafter.notes.tasks.domain.TextFormat.MARKDOWN,
            field("materials", base.materials, draft.materials, current.materials),
            field("materialsFormat", base.materialsFormat, draft.materialsFormat, current.materialsFormat),
            due.first, due.second, tags, links,
            materialsEnabled = field("materialsEnabled", base.materialsEnabled, draft.materialsEnabled, current.materialsEnabled),
            dueReminderLeadMinutes = field("dueReminder", base.dueReminderLeadMinutes, draft.dueReminderLeadMinutes, current.dueReminderLeadMinutes),
            // Reminders merge as one field; order carries no meaning.
            reminders = EditorReminder.normalized(field("reminders", EditorReminder.normalized(base.reminders),
                EditorReminder.normalized(draft.reminders), EditorReminder.normalized(current.reminders)))), conflicts)
    }
}
