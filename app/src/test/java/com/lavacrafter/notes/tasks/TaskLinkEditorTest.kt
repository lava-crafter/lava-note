// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.editor.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TaskLinkEditorTest {
    private val store = MemoryTaskStore()
    private var availability = TargetAvailability.ACTIVE
    private val resolver = object : TargetResolver {
        override val kind = ObjectKinds.NOTE
        override suspend fun resolve(identity: ObjectIdentity) = ResolvedTarget(identity, "note", availability)
    }
    private var nextId = 0
    private val repository = TaskRepository(store, targets=TargetResolvers(listOf(resolver)), newId={ "link-${nextId++}" })
    private val note = ObjectIdentity(ObjectKinds.NOTE, "n1")
    private suspend fun create(): String {
        val session = TaskEditorSession("new", creationId = "new-id",
            value = TaskEditValues(title = "linked", links = listOf(EditorLink(target = note, role = TaskLinkRoles.DESCRIPTION))))
        return (repository.saveEditor(session) as EditorCommit.Saved).taskId
    }

    @Test fun invalidatedPlaceholderSurvivesTextEditAndSameIdentityCannotReconnect() = runBlocking {
        val id = create()
        repository.invalidate(note)
        availability = TargetAvailability.MISSING
        val current = TaskEditValues.from(store.value,id)
        assertTrue(current.links.single().invalidated)
        val edited = current.copy(description="unrelated edit")
        val result = repository.saveEditor(TaskEditorSession("edit", id, "creation", baseline=current, value=edited))
        assertTrue(result is EditorCommit.Saved)
        assertTrue(store.value.references.single().invalidated)
        assertTrue(runCatching { repository.reconnectLink(id, store.value.references.single().id, note) }.isFailure)
        assertTrue(store.value.references.single().invalidated)
    }

    @Test fun newlySelectedUnavailableTargetRejectsWholeEditorCommit() = runBlocking {
        val id = repository.create(NewTask("plain"))
        val before = store.value
        availability = TargetAvailability.IN_TRASH
        val value = TaskEditValues.from(store.value,id).copy(title="partial title", links=listOf(EditorLink(target=note, role=TaskLinkRoles.DESCRIPTION)))
        val base = TaskEditValues.from(store.value,id)
        assertTrue(runCatching { repository.saveEditor(TaskEditorSession("edit",id,"creation",baseline=base,value=value)) }.isFailure)
        assertEquals(before, store.value)
    }

    @Test fun externalMaterialLinkChangeMergesWithDescriptionRoleEdit() = runBlocking {
        val id = create()
        val base = TaskEditValues.from(store.value,id)
        val materialTarget = note.copy(id="n2")
        repository.setLinks(id, listOf(TaskLinkInput(note,TaskLinkRoles.DESCRIPTION), TaskLinkInput(materialTarget,TaskLinkRoles.MATERIAL)))
        val changedDescription = base.copy(links=base.links.map { it.copy(target=note.copy(id="n3")) })
        val result = repository.saveEditor(TaskEditorSession("edit",id,"creation",baseline=base,value=changedDescription)) as EditorCommit.Saved
        assertEquals(setOf("n3", "n2"), result.value.links.map { it.target.id }.toSet())
    }

    @Test fun creationReplayMatchesLinksWithoutTransientReferenceIds() = runBlocking {
        val session = TaskEditorSession("new",creationId="recovery",value=TaskEditValues(title="replay",
            links=listOf(EditorLink(target=note,role=TaskLinkRoles.DESCRIPTION))))
        val first = repository.saveEditor(session) as EditorCommit.Saved
        val second = repository.saveEditor(session)
        assertEquals(first.taskId, (second as EditorCommit.Saved).taskId)
        assertEquals(1, store.value.tasks.size)
        assertEquals(1, store.value.references.size)
    }
}
