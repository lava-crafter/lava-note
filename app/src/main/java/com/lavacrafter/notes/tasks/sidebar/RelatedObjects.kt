// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.sidebar

import com.lavacrafter.notes.library.NaturalNameOrder
import com.lavacrafter.notes.references.ObjectIdentity
import com.lavacrafter.notes.references.ObjectKinds
import com.lavacrafter.notes.tasks.domain.TaskSnapshot

/** A note or folder that a task connects to the open note. [taskTitles] starts with the unfinished tasks. */
internal data class RelatedObject(val identity: ObjectIdentity, val taskTitles: List<String>)

/**
 * The notes and folders that share a task with [note], through its description or its materials. That every
 * task is on the global board connects nothing. [titleOf] gives the title of an object that can be opened,
 * and null for one that is deleted or gone, which is left out.
 *
 * Those of unfinished tasks come first, then the ones with more shared tasks, an earlier due date, and by title.
 */
internal fun relatedObjects(snapshot: TaskSnapshot, note: ObjectIdentity, titleOf: (ObjectIdentity) -> String?): List<RelatedObject> {
    val links = snapshot.references.filter { !it.invalidated && it.source.kind == ObjectKinds.TASK }
    val sharedTasks = links.filter { it.target == note }.mapNotNullTo(hashSetOf()) { link ->
        link.source.id.takeIf { snapshot.tasks[it]?.deletedAtUtcMillis == null && it in snapshot.tasks }
    }
    class Candidate(val identity: ObjectIdentity, val title: String, taskIds: Set<String>) {
        val tasks = taskIds.map(snapshot.tasks::getValue)
            .sortedWith(compareBy({ snapshot.isCompleted(it.id) }, { it.dueAtUtcMillis ?: Long.MAX_VALUE }, { it.title }))
        val unfinished = tasks.filterNot { snapshot.isCompleted(it.id) }
        val due = (unfinished.ifEmpty { tasks }).minOf { it.dueAtUtcMillis ?: Long.MAX_VALUE }
    }
    return links.filter { it.source.id in sharedTasks && it.target != note && it.target.kind in RELATED_KINDS }
        .groupBy({ it.target }, { it.source.id })
        .mapNotNull { (target, taskIds) -> titleOf(target)?.let { Candidate(target, it, taskIds.toSet()) } }
        .sortedWith(
            compareBy<Candidate> { it.unfinished.isEmpty() }.thenByDescending { it.tasks.size }.thenBy { it.due }
                .thenBy(NaturalNameOrder) { it.title }.thenBy { it.identity.id },
        )
        .map { candidate -> RelatedObject(candidate.identity, candidate.tasks.map { it.title }) }
}

private val RELATED_KINDS = setOf(ObjectKinds.NOTE, ObjectKinds.FOLDER)
