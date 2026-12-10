// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import com.lavacrafter.notes.data.backup.ArchivedTaskLibrary
import com.lavacrafter.notes.data.backup.TaskBackupMerger
import com.lavacrafter.notes.data.backup.toArchive
import com.lavacrafter.notes.data.backup.toSnapshot
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.editor.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalSerializationApi::class)
class TaskReminderStorageTest {
    private val store = MemoryTaskStore()
    private var nextId = 0
    private val repository = TaskRepository(store, targets = TargetResolvers(emptyList()), newId = { "id-${nextId++}" })
    private val first = EditorReminder("r1", atUtcMillis = 2_000, message = "  Call the printer  ")
    private val second = EditorReminder("r2", atUtcMillis = 1_000)

    private suspend fun createWithReminders(): String {
        val session = TaskEditorSession("new", creationId = "task", value = TaskEditValues(title = "Task",
            dueReminderLeadMinutes = 15, reminders = listOf(first, second)))
        return (repository.saveEditor(session) as EditorCommit.Saved).taskId
    }

    private suspend fun save(id: String, edit: (TaskEditValues) -> TaskEditValues): EditorCommit {
        val base = TaskEditValues.from(store.value, id)
        return repository.saveEditor(TaskEditorSession("edit", id, "creation", baseline = base, value = edit(base)))
    }

    @Test fun editorSaveStoresTrimmedRemindersAndLeadAndReadsThemBackInTimeOrder() = runBlocking {
        val id = createWithReminders()
        assertEquals(15, store.value.tasks.getValue(id).dueReminderLeadMinutes)
        assertEquals(listOf(TaskReminder("r2", id, 1_000), TaskReminder("r1", id, 2_000, "Call the printer")), store.value.remindersFor(id))
        assertEquals(listOf(second, first.copy(message = "Call the printer")), TaskEditValues.from(store.value, id).reminders)
        // A replayed creation (crash before the draft was cleared) matches instead of conflicting.
        val replay = repository.saveEditor(TaskEditorSession("new", creationId = "task", value = TaskEditValues(title = "Task",
            dueReminderLeadMinutes = 15, reminders = listOf(first, second))))
        assertTrue(replay is EditorCommit.Saved)
        assertEquals(2, store.value.reminders.size)
    }

    @Test fun editingReplacesTheTasksRemindersAndLeavesOtherTasksAlone() = runBlocking {
        val id = createWithReminders()
        val other = repository.create(NewTask("Other"))
        save(other) { it.copy(reminders = listOf(EditorReminder("other-r", 5_000))) }
        val before = store.value.tasks.getValue(id).updatedAtUtcMillis
        save(id) { it.copy(reminders = it.reminders.filter { r -> r.id == "r1" } + EditorReminder("r3", 3_000, "New"),
            dueReminderLeadMinutes = DueReminder.OFF) }
        assertEquals(listOf("r1", "r3"), store.value.remindersFor(id).map { it.id })
        assertEquals(listOf("other-r"), store.value.remindersFor(other).map { it.id })
        assertEquals(DueReminder.OFF, store.value.tasks.getValue(id).dueReminderLeadMinutes)
        assertTrue(store.value.tasks.getValue(id).updatedAtUtcMillis >= before)
        // A reminder ID that belongs to another task is refused, and nothing is written.
        val snapshot = store.value
        assertTrue(runCatching { save(id) { it.copy(reminders = listOf(EditorReminder("other-r", 9_000))) } }.isFailure)
        assertEquals(snapshot, store.value)
    }

    @Test fun concurrentReminderEditsConflictButUnrelatedFieldsMerge() = runBlocking {
        val id = createWithReminders()
        val base = TaskEditValues.from(store.value, id)
        save(id) { it.copy(reminders = emptyList()) }
        val conflict = repository.saveEditor(TaskEditorSession("edit", id, "creation", baseline = base,
            value = base.copy(reminders = base.reminders + EditorReminder("r9", 9_000))))
        assertEquals(EditorCommit.Conflict(setOf("reminders")), conflict)
        val merged = repository.saveEditor(TaskEditorSession("edit", id, "creation", baseline = base,
            value = base.copy(dueReminderLeadMinutes = 60)))
        assertTrue(merged is EditorCommit.Saved)
        assertTrue(store.value.remindersFor(id).isEmpty())
        assertEquals(60, store.value.tasks.getValue(id).dueReminderLeadMinutes)
    }

    @Test fun remindersInAnotherOrderAreNotAnEdit() = runBlocking {
        val id = createWithReminders()
        val base = TaskEditValues.from(store.value, id)
        save(id) { it.copy(reminders = it.reminders + EditorReminder("external", 3_000)) }
        val result = repository.saveEditor(TaskEditorSession("edit", id, "creation", baseline = base,
            value = base.copy(title = "Renamed", reminders = base.reminders.reversed())))
        assertTrue(result is EditorCommit.Saved)
        assertEquals(listOf("r2", "r1", "external"), store.value.remindersFor(id).map { it.id })
        assertEquals("Renamed", store.value.tasks.getValue(id).title)
    }

    @Test fun validationRejectsBadLeadsLongMessagesAndOrphanReminders() = runBlocking {
        val id = createWithReminders()
        val before = store.value
        assertTrue(runCatching { save(id) { it.copy(dueReminderLeadMinutes = -5) } }.isFailure)
        assertTrue(runCatching { save(id) { it.copy(dueReminderLeadMinutes = DueReminder.MAX_LEAD_MINUTES + 1) } }.isFailure)
        assertTrue(runCatching { save(id) { it.copy(reminders = listOf(EditorReminder("long", 1, "x".repeat(TaskReminder.MAX_MESSAGE_LENGTH + 1)))) } }.isFailure)
        assertTrue(runCatching { save(id) { it.copy(reminders = listOf(EditorReminder("", 1))) } }.isFailure)
        assertEquals(before, store.value)
        assertTrue(runCatching { TaskRepository.validate(before.copy(reminders = before.reminders + ("x" to TaskReminder("x", "missing", 1)))) }.isFailure)
        // Surrounding spaces do not count against the length.
        assertTrue(save(id) { it.copy(reminders = listOf(EditorReminder("ok", 1, " " + "x".repeat(TaskReminder.MAX_MESSAGE_LENGTH) + " "))) } is EditorCommit.Saved)
    }

    @Test fun trashKeepsRemindersPermanentDeletionRemovesThemAndCopyKeepsOnlyTheLead() = runBlocking {
        val id = createWithReminders()
        val keep = repository.create(NewTask("Keep"))
        save(keep) { it.copy(reminders = listOf(EditorReminder("keep-r", 1))) }
        val copy = repository.copy(id, store.value.roles.globalBoardId)
        assertEquals(15, store.value.tasks.getValue(copy).dueReminderLeadMinutes)
        assertTrue(store.value.remindersFor(copy).isEmpty())
        repository.delete(setOf(id))
        assertEquals(2, store.value.remindersFor(id).size)
        repository.restore(setOf(id))
        repository.delete(setOf(id))
        repository.permanentlyDelete(setOf(id))
        assertEquals(setOf("keep-r"), store.value.reminders.keys)
    }

    @Test fun archiveRoundTripsRemindersAndOldArchivesHaveNone() = runBlocking {
        val id = createWithReminders()
        val archive = store.value.toArchive()
        val decoded = ProtoBuf.decodeFromByteArray<ArchivedTaskLibrary>(ProtoBuf.encodeToByteArray(archive))
        assertEquals(store.value.reminders, decoded.toSnapshot().reminders)
        assertEquals(15, decoded.toSnapshot().tasks.getValue(id).dueReminderLeadMinutes)
        val old = archive.copy(reminders = emptyList(), tasks = archive.tasks.map { it.copy(dueReminderLeadMinutes = null) })
        val oldSnapshot = ProtoBuf.decodeFromByteArray<ArchivedTaskLibrary>(ProtoBuf.encodeToByteArray(old)).toSnapshot()
        assertTrue(oldSnapshot.reminders.isEmpty())
        assertNull(oldSnapshot.tasks.getValue(id).dueReminderLeadMinutes)
        assertTrue(runCatching { archive.copy(reminders = archive.reminders + archive.reminders.first()).toSnapshot() }.isFailure)
        assertTrue(runCatching { archive.copy(reminders = archive.reminders + archive.reminders.first().copy(id = "x", taskId = "missing")).toSnapshot() }.isFailure)
    }

    @Test fun importGivesRemindersNewIdsOnTheImportedTasks() = runBlocking {
        val id = createWithReminders()
        val source = store.value
        val merged = TaskBackupMerger.merge(source, source, restoreInitialConfiguration = false, targetIdentities = emptyMap())
        val imported = merged.tasks.keys - source.tasks.keys
        assertEquals(1, imported.size)
        val importedReminders = merged.remindersFor(imported.single())
        assertEquals(listOf(1_000L, 2_000L), importedReminders.map { it.atUtcMillis })
        assertEquals(listOf("", "Call the printer"), importedReminders.map { it.message })
        assertTrue(importedReminders.none { it.id in source.reminders })
        assertEquals(source.remindersFor(id), merged.remindersFor(id))
        assertEquals(15, merged.tasks.getValue(imported.single()).dueReminderLeadMinutes)
    }
}
