// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.sidebar

import com.lavacrafter.notes.references.ObjectIdentity
import com.lavacrafter.notes.references.ObjectKinds
import com.lavacrafter.notes.references.ObjectReference
import com.lavacrafter.notes.tasks.domain.TaskDefaults
import com.lavacrafter.notes.tasks.domain.TaskLinkRoles
import com.lavacrafter.notes.tasks.domain.TaskRecord
import com.lavacrafter.notes.tasks.domain.TaskSnapshot
import com.lavacrafter.notes.tasks.domain.TaskTagAssignment
import org.junit.Assert.assertEquals
import org.junit.Test

class RelatedObjectsTest {
    private val open = note("open")
    private var tasks = emptyList<TaskRecord>()
    private var links = emptyList<ObjectReference>()
    private var completed = emptySet<String>()
    private var gone = emptySet<String>()

    private fun note(id: String) = ObjectIdentity(ObjectKinds.NOTE, id)

    /** A task named like its ID, connected to the open note and [others]. */
    private fun task(id: String, vararg others: ObjectIdentity, due: Long? = null, deleted: Boolean = false, invalidated: Boolean = false, done: Boolean = false) {
        tasks = tasks + TaskRecord(id, id, 1, 1, dueAtUtcMillis = due, deletedAtUtcMillis = if (deleted) 5 else null)
        val source = ObjectIdentity(ObjectKinds.TASK, id)
        links = links + ObjectReference("$id-open", source, open, TaskLinkRoles.DESCRIPTION) +
            others.map { ObjectReference("$id-${it.id}", source, it, TaskLinkRoles.MATERIAL, invalidated) }
        if (done) completed = completed + id
    }

    private fun related(): List<Pair<String, List<String>>> {
        val base: TaskSnapshot = TaskDefaults.snapshot()
        val snapshot = base.copy(
            tasks = tasks.associateBy { it.id }, references = links.toSet(),
            assignments = completed.mapTo(hashSetOf()) { TaskTagAssignment(it, base.roles.completedTagId) },
        )
        return relatedObjects(snapshot, open) { identity -> identity.id.takeUnless { it in gone } }.map { it.identity.id to it.taskTitles }
    }

    @Test
    fun aSharedTaskConnectsThroughItsDescriptionAndItsMaterials() {
        val folder = ObjectIdentity(ObjectKinds.FOLDER, "folder")
        task("both", note("other"), folder)
        // A task of its own for another note, on the global board like every task.
        val apart = ObjectIdentity(ObjectKinds.TASK, "apart")
        tasks = tasks + TaskRecord("apart", "apart", 1, 1)
        links = links + ObjectReference("apart", apart, note("stranger"), TaskLinkRoles.DESCRIPTION)
        assertEquals(listOf("folder" to listOf("both"), "other" to listOf("both")), related())
    }

    @Test
    fun deletedTasksDeadLinksAndWhatIsGoneConnectNothing() {
        task("deleted", note("a"), deleted = true)
        task("dead link", note("b"), invalidated = true)
        task("live", note("gone"), ObjectIdentity("attachment.v1", "file"))
        gone = setOf("gone")
        assertEquals(emptyList<Any>(), related())
    }

    @Test
    fun unfinishedTasksComeFirstThenMoreSharedOnesThenTheNearestDate() {
        task("done 1", note("finished"), note("twice"), done = true)
        task("done 2", note("finished"), done = true)
        task("done 3", note("finished"), done = true)
        task("later", note("later"), due = 200)
        task("soon", note("soon"), note("twice"), due = 100)
        task("undated", note("page 10"), note("page 2"))
        assertEquals(
            listOf(
                "twice" to listOf("soon", "done 1"),
                "soon" to listOf("soon"),
                "later" to listOf("later"),
                "page 2" to listOf("undated"),
                "page 10" to listOf("undated"),
                "finished" to listOf("done 1", "done 2", "done 3"),
            ),
            related(),
        )
    }
}
