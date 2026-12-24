// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.editor.*
import java.time.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TaskEditorRepositoryTest {
    private val store = MemoryTaskStore()
    private var now = Instant.parse("2026-10-07T12:00:00Z").toEpochMilli()
    private var zone = ZoneId.of("UTC")
    private val clock = object : Clock() {
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant() = Instant.ofEpochMilli(now)
    }
    private val time = TaskTime(clock) { zone }
    private var idCounter = 0
    private val repository = TaskRepository(store, time, TargetResolvers(emptyList()), { "id-${idCounter++}" })
    private suspend fun create(values: TaskEditValues = TaskEditValues(title = "base")) =
        (repository.saveEditor(TaskEditorSession("s", creationId = "draft", value = values)) as EditorCommit.Saved).taskId
    private suspend fun session(id: String) = TaskEditorSession("s", id, "draft", baseline = TaskEditValues.from(store.value, id), value = TaskEditValues.from(store.value, id))
    private suspend fun save(session: TaskEditorSession) = repository.saveEditor(session)

    @Test fun editedFieldsMergeWithIndependentExternalChanges() = runBlocking {
        val id = create(TaskEditValues(title = "base", description = "d", materials = "m"))
        val edit = session(id).let { it.copy(value = it.value.copy(title = "mine")) }
        repository.updateContent(id, TaskContent("base", "external", TextFormat.PLAIN, "external materials", TextFormat.PLAIN, false))
        val result = save(edit) as EditorCommit.Saved
        assertEquals("mine", result.value.title)
        assertEquals("external", result.value.description)
        assertEquals("external materials", result.value.materials)
    }

    @Test fun sameFieldConflictLeavesSnapshotUnchanged() = runBlocking {
        val id = create()
        val edit = session(id).let { it.copy(value = it.value.copy(title = "mine")) }
        repository.updateContent(id, TaskContent("theirs", "", TextFormat.PLAIN, "", TextFormat.PLAIN, false))
        val before = store.value
        assertEquals(EditorCommit.Conflict(setOf("title")), save(edit))
        assertEquals(before, store.value)
    }

    @Test fun tagGroupsMergeIndependentlyAndExternalCategoryIsKept() = runBlocking {
        val id = create(TaskEditValues(title="x", tagIds=setOf("status-0", "category-0")))
        val edit = session(id).let { it.copy(value=it.value.copy(tagIds=it.value.tagIds - "status-0" + "status-1")) }
        repository.batch(setOf(id), listOf(TaskBatchOperation.AddTags(setOf("category-1"))))
        val result = save(edit) as EditorCommit.Saved
        assertTrue("category-0" in result.value.tagIds); assertTrue("category-1" in result.value.tagIds)
        assertEquals(setOf("status-1"), result.value.tagIds.filter { it.startsWith("status-") }.toSet())
    }

    @Test fun textFormatsAndDescriptionMaterialRolesAreIndependent() = runBlocking {
        val id = create(TaskEditValues(title="x", description="old", descriptionFormat=TextFormat.PLAIN,
            materials="material", materialsFormat=TextFormat.PLAIN))
        val base = session(id)
        repository.updateContent(id, TaskContent("x", "outside", TextFormat.MARKDOWN, "material", TextFormat.PLAIN, false))
        val result = save(base.copy(value=base.value.copy(materials="edited", materialsFormat=TextFormat.MARKDOWN))) as EditorCommit.Saved
        assertEquals("outside", result.value.description)
        assertEquals(TextFormat.MARKDOWN, result.value.descriptionFormat)
        assertEquals("edited", result.value.materials)
        assertEquals(TextFormat.MARKDOWN, result.value.materialsFormat)
    }

    @Test fun deletedAndPermanentlyRemovedTasksConflictWithoutResurrection() = runBlocking {
        val id = create(); val old = session(id)
        repository.delete(setOf(id))
        assertEquals(EditorCommit.Conflict(setOf("deleted")), save(old))
        repository.permanentlyDelete(setOf(id))
        assertEquals(EditorCommit.Conflict(setOf("missing")), save(old))
        assertFalse(id in store.value.tasks)
    }

    @Test fun explicitEmptyStatusWinsCreationAndReplayIsIdempotent() = runBlocking {
        val value = TaskEditValues(title="empty", tagIds=setOf("category-0"))
        val same = TaskEditorSession("s", creationId="stable", value=value)
        val id = (save(same) as EditorCommit.Saved).taskId
        assertTrue(store.value.tagsFor(id).none { it.groupId == "status" })
        assertEquals(EditorCommit.Saved(id, TaskEditValues.from(store.value,id)), save(same))
        assertEquals(1, store.value.tasks.size)
    }

    @Test fun disabledOldAssignmentsArePreservedButCannotBeNewlyAssigned() = runBlocking {
        val id = create(TaskEditValues(title="x", tagIds=setOf("status-0", "category-0")))
        repository.updateTag("category-0", "Old", false)
        val old = session(id)
        assertTrue(save(old) is EditorCommit.Saved)
        val changed = old.copy(value=old.value.copy(tagIds=old.value.tagIds - "category-0"))
        assertTrue(save(changed) is EditorCommit.Saved)
        val new = TaskEditorSession("new", creationId = "other", value = old.value.copy(title = "other"))
        assertTrue(save(new) is EditorCommit.Saved)
        assertEquals(setOf("status-0"), store.value.tagsFor("other").map { it.id }.toSet())
        val added = session("other").let { it.copy(value = it.value.copy(tagIds = it.value.tagIds + "category-0")) }
        assertTrue(runCatching { save(added) }.isFailure)
    }

    @Test fun dueDateOnlyIsUtcStableAndUsesLocalEndOfDay() = runBlocking {
        zone = ZoneId.of("America/Los_Angeles")
        val date = LocalDate.parse("2026-10-07")
        val due = time.input(date)
        val id = create(TaskEditValues(title="date", dueAtUtcMillis=due, dueDateOnly=true))
        val loaded = TaskEditValues.from(store.value,id)
        assertEquals(due, loaded.dueAtUtcMillis)
        assertTrue(loaded.dueDateOnly)
        assertEquals(date.atTime(23,59).atZone(zone).toInstant().toEpochMilli(), due)
    }

    @Test fun noOpSaveDoesNotChangeUpdatedAt() = runBlocking {
        val id = create(); val old = session(id); val updated = store.value.tasks.getValue(id).updatedAtUtcMillis
        now += 60_000
        assertTrue(save(old) is EditorCommit.Saved)
        assertEquals(updated, store.value.tasks.getValue(id).updatedAtUtcMillis)
    }

    private suspend fun change(change: (TaskSnapshot) -> TaskSnapshot) = store.transaction { change(it) to Unit }

    @Test fun aNewTaskOutlivesItsColumnAndTagsBeingTurnedOff() = runBlocking {
        val draft = TaskEditorSession("s", creationId = "new", boardId = "global", columnKey = "tag:status-1",
            value = TaskEditValues(title = "x", tagIds = setOf("status-1", "category-0")), hasStatus = true)
        change { it.copy(columns = it.columns.filter { column -> column.tagId != "status-1" }.toSet()) }
        repository.updateTag("status-1", "Off", false)
        repository.updateTag("category-0", "Off too", false)
        assertTrue(save(draft) is EditorCommit.Saved)
        assertEquals(listOf(store.value.roles.defaultTagId), store.value.tagsFor("new").map { it.id })
        // The app died before it could clear the draft.
        assertTrue(save(draft) is EditorCommit.Saved)
        assertEquals(1, store.value.tasks.size)
    }

    @Test fun losingAnotherTagDoesNotGiveATaskWithoutStatusOne() = runBlocking {
        val draft = TaskEditorSession("s", creationId = "new", value = TaskEditValues(title = "x", tagIds = setOf("category-0")), hasStatus = false)
        repository.deleteTag("category-0")
        assertTrue(save(draft) is EditorCommit.Saved)
        assertTrue(store.value.tagsFor("new").isEmpty())
    }

    @Test fun aTagDeletedAfterTheTaskWasCreatedIsNoConflict() = runBlocking {
        val draft = TaskEditorSession("s", creationId = "new", value = TaskEditValues(title = "x", tagIds = setOf("status-0", "category-0")), hasStatus = true)
        assertTrue(save(draft) is EditorCommit.Saved)
        repository.deleteTag("category-0")
        assertTrue(save(draft) is EditorCommit.Saved)
    }

    @Test fun aLostTagWasTheStatusIfTheDraftHadOne() = runBlocking {
        val library = store.value
        fun draft(hasStatus: Boolean?, vararg tags: String) =
            TaskEditorSession("s", creationId = "new", value = TaskEditValues(tagIds = tags.toSet()), hasStatus = hasStatus)
        fun after(before: TaskEditorSession?, vararg tags: String) = TaskEditValues(tagIds = tags.toSet()).hasStatus(library, before)
        assertEquals(true, after(null, "status-0"))
        assertEquals(false, after(draft(true, "status-0"), "category-0"))
        assertEquals(true, after(draft(true, "gone"), "gone", "category-0"))
        // The status was there and the user cleared it, so what is gone was something else.
        assertEquals(false, after(draft(true, "status-0", "gone"), "gone"))
    }

    @Test fun anExistingTaskWithoutStatusGetsNoneForALostCategory() = runBlocking {
        val id = create(TaskEditValues(title = "x", tagIds = setOf("status-0")))
        val opened = session(id)
        val edited = opened.copy(value = opened.value.copy(tagIds = opened.value.tagIds + "category-0"), hasStatus = true)
        change { it.copy(assignments = it.assignments.filter { row -> row.taskId != id }.toSet()) }
        repository.deleteTag("category-0")
        assertTrue(save(edited) is EditorCommit.Saved)
        assertTrue(store.value.tagsFor(id).isEmpty())
    }
}
