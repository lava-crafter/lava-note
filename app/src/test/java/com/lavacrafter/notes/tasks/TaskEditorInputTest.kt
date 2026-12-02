// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.editor.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.Clock
import java.time.ZoneId
import java.time.LocalDate

class TaskEditorInputTest {
    private val store = MemoryTaskStore()
    private val time = TaskTime(Clock.systemUTC()) { ZoneId.of("America/New_York") }
    private val repository = TaskRepository(store, time, TargetResolvers(emptyList()))
    @Test fun validUnappliedDateOnlyInputCommitsAtLocal2359AndClearsDraftBuffer() = runBlocking {
        val values = TaskEditValues(title = "Date", dueDateInput = "2026-03-08", dueTimeInput = "")
        val saved = repository.saveEditor(TaskEditorSession("draft", creationId = "date", value = values)) as EditorCommit.Saved
        assertEquals(time.input(LocalDate.of(2026, 3, 8)), saved.value.dueAtUtcMillis)
        assertTrue(saved.value.dueDateOnly)
        assertNull(saved.value.dueDateInput)
        assertNull(saved.value.dueTimeInput)
        assertEquals(saved, repository.saveEditor(TaskEditorSession("draft", creationId = "date", value = values)))
    }
    @Test fun invalidUnappliedInputCannotCommitAnyPartialContentOrTask() = runBlocking {
        val before = store.value
        val invalid = TaskEditValues(title = "No partial write", dueDateInput = "2026-02-30", dueTimeInput = "")
        assertTrue(runCatching { repository.saveEditor(TaskEditorSession("draft", creationId = "invalid", value = invalid)) }.isFailure)
        assertEquals(before, store.value)
    }
    @Test fun presentationAndResolutionSupportIndependentFutureKindsWithoutTaskEntity() = runBlocking {
        val identity = ObjectIdentity("attachment.v2", "not-a-note-id")
        val resolver = object : TargetResolver {
            override val kind = identity.kind
            override suspend fun resolve(identity: ObjectIdentity) = ResolvedTarget(identity, "Attachment", TargetAvailability.ACTIVE)
        }
        val presenters = TargetPresentations(listOf(object : TargetPresentationAdapter {
            override val kind = identity.kind
            override fun present(target: ResolvedTarget) = PresentedTarget(target.title!!, "Attachment", target.availability)
        }))
        assertEquals("Attachment", presenters.present(TargetResolvers(listOf(resolver)).resolve(identity)).kindLabel)
        assertEquals(TargetAvailability.UNSUPPORTED, TargetResolvers(emptyList()).resolve(identity).availability)
    }
}
