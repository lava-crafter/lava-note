// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.editor.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TaskMaterialsContractTest {
    private val store = MemoryTaskStore()
    private val target = ObjectIdentity(ObjectKinds.NOTE, "1")
    private val targets = TargetResolvers(listOf(object : TargetResolver {
        override val kind = ObjectKinds.NOTE
        override suspend fun resolve(identity: ObjectIdentity) = ResolvedTarget(identity, "Note", TargetAvailability.ACTIVE)
    }))
    private val repository = TaskRepository(store, targets = targets)

    @Test fun newTasksDefaultOffAndEveryDescriptionWriteUsesMarkdownWithoutRewritingText() = runBlocking {
        val raw = "# Plain bytes\n**untouched** 📝  \n"
        val id = repository.create(NewTask("New", description = raw, descriptionFormat = TextFormat.PLAIN))
        assertFalse(repository.snapshot().tasks.getValue(id).materialsEnabled)
        assertEquals(TextFormat.MARKDOWN, repository.snapshot().tasks.getValue(id).descriptionFormat)
        repository.updateContent(id, TaskContent("New", raw, TextFormat.PLAIN, "hidden body", TextFormat.PLAIN, false))
        val base = TaskEditValues.from(repository.snapshot(), id)
        val saved = repository.saveEditor(TaskEditorSession("edit", id, "unused", baseline = base, value = base.copy(descriptionFormat = TextFormat.PLAIN))) as EditorCommit.Saved
        assertEquals(TextFormat.MARKDOWN, saved.value.descriptionFormat)
        assertEquals(raw, saved.value.description)
        assertEquals("hidden body", saved.value.materials)
    }

    @Test fun disableAndCopyPreserveBodyAndMaterialReferences() = runBlocking {
        val id = repository.create(NewTask("Original", materials = "# Guide", materialsEnabled = true,
            links = listOf(TaskLinkInput(target, TaskLinkRoles.MATERIAL))))
        val base = TaskEditValues.from(repository.snapshot(), id)
        repository.saveEditor(TaskEditorSession("hide", id, "unused", baseline = base, value = base.copy(materialsEnabled = false)))
        val copy = repository.copy(id, repository.snapshot().roles.globalBoardId)
        val snapshot = repository.snapshot()
        for (taskId in listOf(id, copy)) {
            assertFalse(snapshot.tasks.getValue(taskId).materialsEnabled)
            assertEquals("# Guide", snapshot.tasks.getValue(taskId).materials)
            assertEquals(target, snapshot.references.single { it.source.id == taskId }.target)
        }
        val latest = TaskEditValues.from(snapshot, copy)
        repository.saveEditor(TaskEditorSession("show", copy, "unused", baseline = latest, value = latest.copy(materialsEnabled = true)))
        assertTrue(repository.snapshot().tasks.getValue(copy).materialsEnabled)
    }

    @Test fun visibilityMergesIndependentlyFromConcurrentBodyAndLinkEdits() = runBlocking {
        val id = repository.create(NewTask("Merge", materials = "old", materialsEnabled = true))
        val base = TaskEditValues.from(repository.snapshot(), id)
        repository.updateContent(id, TaskContent("Merge", "", TextFormat.PLAIN, "external body", TextFormat.PLAIN, true))
        repository.setLinks(id, listOf(TaskLinkInput(target, TaskLinkRoles.MATERIAL)))
        val saved = repository.saveEditor(TaskEditorSession("hide", id, "unused", baseline = base,
            value = base.copy(materialsEnabled = false))) as EditorCommit.Saved
        assertFalse(saved.value.materialsEnabled)
        assertEquals("external body", saved.value.materials)
        assertEquals(target, saved.value.links.single().target)
    }

    @Test fun concurrentVisibilityChangeIsKeptWhenOnlyDescriptionWasEdited() = runBlocking {
        val id = repository.create(NewTask("Merge", materials = "body", materialsEnabled = true))
        val base = TaskEditValues.from(repository.snapshot(), id)
        repository.updateContent(id, TaskContent("Merge", "", TextFormat.MARKDOWN, "body", TextFormat.PLAIN, false))
        val saved = repository.saveEditor(TaskEditorSession("body", id, "unused", baseline = base,
            value = base.copy(description = "# edited"))) as EditorCommit.Saved
        assertFalse(saved.value.materialsEnabled)
        assertEquals("# edited", saved.value.description)
    }
}
