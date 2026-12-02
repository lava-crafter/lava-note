// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import java.time.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

internal class MemoryTaskStore(var value: TaskSnapshot = TaskDefaults.snapshot()) : TaskStore {
    override suspend fun snapshot() = value
    override suspend fun <T> transaction(block: suspend (TaskSnapshot) -> Pair<TaskSnapshot, T>): T {
        val (after, result) = block(value)
        value = after
        return result
    }
}

class TaskRepositoryTest {
    private val store = MemoryTaskStore()
    private var millis = Instant.parse("2026-10-07T12:00:00Z").toEpochMilli()
    private var zone = ZoneId.of("UTC")
    private val clock = object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant(): Instant = Instant.ofEpochMilli(millis)
    }
    private val time = TaskTime(clock) { zone }
    private var nextId = 0
    private var availability = TargetAvailability.ACTIVE
    private val resolvers = TargetResolvers(listOf(ObjectKinds.NOTE, ObjectKinds.FOLDER).map { type -> object : TargetResolver {
        override val kind = type
        override suspend fun resolve(identity: ObjectIdentity) = ResolvedTarget(identity, "Target", availability)
    } })
    private val repository = TaskRepository(store, time, resolvers, { "id-${nextId++}" })
    private suspend fun fails(block: suspend () -> Unit) { assertTrue("Expected rejected transaction", runCatching { block() }.isFailure) }
    private fun assigned(id: String, groupId: String = "status") = store.value.tagsFor(id).filter { it.groupId == groupId }.map { it.id }.toSet()
    private suspend fun add(title: String = "Task", tags: Set<String> = emptySet()) = repository.create(NewTask(title, tagIds = tags))
    private fun ids(column: ProjectedColumn) = column.tasks.map { it.task.id }

    @Test fun singleSelectionReplacesButMultiSelectionAccumulates() = runBlocking {
        val id = add(tags = setOf("status-1", "category-0", "category-1"))
        assertEquals(setOf("status-1"), assigned(id))
        assertEquals(setOf("category-0", "category-1"), assigned(id, "category"))
        repository.batch(setOf(id), listOf(TaskBatchOperation.AddTags(setOf("status-2"))))
        assertEquals(setOf("status-2"), assigned(id))
        val before = store.value
        fails { add(tags = setOf("status-0", "status-1")) }
        assertEquals(before, store.value)
    }

    @Test fun emptyStatusCompletionAndReopenRestoresExplicitEmpty() = runBlocking {
        val id = add()
        repository.batch(setOf(id), listOf(TaskBatchOperation.SetGroupTags("status", emptySet())))
        repository.complete(id)
        assertTrue(store.value.isCompleted(id))
        repository.complete(id)
        repository.reopen(id)
        assertTrue(assigned(id).isEmpty())
        assertFalse(store.value.isCompleted(id))
    }

    @Test fun completingViaBatchGroupReplacementCapturesOriginalStatus() = runBlocking {
        val id = add(tags = setOf("status-1"))
        repository.batch(setOf(id), listOf(TaskBatchOperation.SetGroupTags("status", setOf("status-3"))))
        repository.reopen(id)
        assertEquals(setOf("status-1"), assigned(id))
    }

    @Test fun deletedOrDisabledPreviousStatusFallsBackToDefault() = runBlocking {
        val id = add(tags = setOf("status-1"))
        repository.complete(id)
        repository.deleteTag("status-1")
        repository.reopen(id)
        assertEquals(setOf("status-0"), assigned(id))
        val other = add(tags = setOf("status-2"))
        repository.complete(other)
        repository.updateTag("status-2", "in progress", false)
        repository.reopen(other)
        assertEquals(setOf("status-0"), assigned(other))
    }

    @Test fun rolesProtectedAndCompletedAssociationsMigrateAtomically() = runBlocking {
        val id = add(tags = setOf("status-1"))
        repository.complete(id)
        fails { repository.deleteTag("status-0") }
        fails { repository.updateTag("status-3", "done", false) }
        fails { repository.deleteGroup("status") }
        repository.replaceRoles("status-2", "status-1", deleteTagIds = setOf("status-3"), disableTagIds = setOf("status-0"))
        assertTrue(store.value.isCompleted(id))
        assertEquals(setOf("status-2"), assigned(id))
        assertFalse("status-3" in store.value.tags)
        repository.reopen(id)
        assertEquals(setOf("status-1"), assigned(id))
        val before = store.value
        fails { repository.replaceRoles("category-0", "status-1", deleteTagIds = setOf("status-2")) }
        assertEquals(before, store.value)
    }

    @Test fun groupTypeImmutableAndNamesAreCaseInsensitiveWithinTheirScope() = runBlocking {
        fails { repository.createGroup(" STATUS ", TagSelection.MULTIPLE) }
        fails { repository.createTag("category", "CODING") }
        val group = repository.createGroup("Other", TagSelection.SINGLE)
        repository.createTag(group, "coding")
        repository.renameGroup(group, "New name")
        assertEquals(TagSelection.SINGLE, store.value.groups.getValue(group).selection)
        assertEquals(3, store.value.groups.size)
    }

    @Test fun ordinaryMembershipIsExplicitAndDoesNotChangeModifiedTime() = runBlocking {
        val id = add()
        val board = repository.createBoard("Project", TaskScopes.tags("status"))
        assertTrue(repository.project(board).all { it.tasks.isEmpty() })
        val updated = store.value.tasks.getValue(id).updatedAtUtcMillis
        millis += 1000
        repository.batch(setOf(id), listOf(TaskBatchOperation.AddToBoard(board)))
        assertEquals(updated, store.value.tasks.getValue(id).updatedAtUtcMillis)
        assertEquals(listOf(id), repository.project(board).flatMap { ids(it) })
        fails { repository.batch(setOf(id), listOf(TaskBatchOperation.RemoveFromBoard("global"))) }
        fails { repository.deleteBoard("global") }
        repository.deleteBoard(board)
        assertTrue(id in store.value.tasks)
        assertEquals(listOf(id), repository.project("global").flatMap { ids(it) })
    }

    @Test fun failedBatchHasNoPartialContentMembershipOrOrderChanges() = runBlocking {
        val a = add("A"); val b = add("B")
        val before = store.value
        fails { repository.batch(setOf(a, b), listOf(TaskBatchOperation.SetDue(12L), TaskBatchOperation.AddTags(setOf("missing")))) }
        assertEquals(before, store.value)
        fails { repository.batch(setOf(a, "missing"), listOf(TaskBatchOperation.Delete)) }
        assertEquals(before, store.value)
        fails { add(" ") }
        assertEquals(before, store.value)
    }

    @Test fun newTaskColumnOverridesDefaultStatusAndFallbackDoesNotSupplyClassification() = runBlocking {
        val ready = repository.create(NewTask("Ready"), columnKey = TaskScopes.tag("status-1"))
        assertEquals(setOf("status-1"), assigned(ready))
        val fallback = repository.create(NewTask("Other"), columnKey = TaskScopes.FALLBACK)
        assertEquals(setOf("status-0"), assigned(fallback))
        assertEquals(listOf(fallback), ids(repository.project("global").first { it.key == TaskScopes.tag("status-0") }))
    }

    @Test fun copyResetsStatusPreservesContentDeadlineAndLinksWithoutCopyingTargets() = runBlocking {
        val note = ObjectIdentity(ObjectKinds.NOTE, "42")
        val id = repository.create(NewTask("Original", description = "**text**", descriptionFormat = TextFormat.MARKDOWN,
            materials = "Materials", dueAtUtcMillis = 123L, dueDateOnly = true, tagIds = setOf("status-1", "category-0"),
            links = listOf(TaskLinkInput(note, TaskLinkRoles.DESCRIPTION), TaskLinkInput(note, TaskLinkRoles.MATERIAL))))
        repository.complete(id)
        val copy = repository.copy(id, "global")
        assertEquals("Original 副本", store.value.tasks.getValue(copy).title)
        assertEquals(setOf("status-0"), assigned(copy))
        assertEquals(setOf("category-0"), assigned(copy, "category"))
        assertEquals(123L, store.value.tasks.getValue(copy).dueAtUtcMillis)
        assertEquals(TextFormat.MARKDOWN, store.value.tasks.getValue(copy).descriptionFormat)
        assertEquals(setOf(id, copy), repository.referencesTo(note).map { it.source.id }.toSet())
        assertEquals(4, repository.referencesTo(note).size)
    }

    @Test fun deleteRestorePreservesValidRelationsAndDeletedTagDoesNotReturn() = runBlocking {
        val id = add(tags = setOf("category-0"))
        val board = repository.createBoard("Project", TaskScopes.DATES)
        repository.batch(setOf(id), listOf(TaskBatchOperation.AddToBoard(board)))
        repository.delete(setOf(id))
        assertTrue(repository.project("global").all { it.tasks.isEmpty() })
        fails { repository.complete(id) }
        repository.deleteTag("category-0")
        repository.deleteBoard(board)
        repository.restore(setOf(id))
        assertTrue(assigned(id, "category").isEmpty())
        assertEquals(setOf(BoardMembership("global", id)), store.value.memberships)
        fails { repository.permanentlyDelete(setOf(id)) }
        repository.delete(setOf(id)); repository.permanentlyDelete(setOf(id))
        assertTrue(store.value.tasks.isEmpty())
        assertTrue(store.value.orders.isEmpty())
    }

    @Test fun disabledColumnsHideWithoutRemovingAssignmentsOrConfiguration() = runBlocking {
        val id = add(tags = setOf("status-1"))
        val oldColumns = store.value.columns
        repository.updateTag("status-1", "ready", false)
        assertEquals(oldColumns, store.value.columns)
        assertEquals(listOf(id), ids(repository.project("global").last()))
        assertEquals(setOf("status-1"), repository.project("global").last().tasks.single().disabledTagIds)
        fails { add(tags = setOf("status-1")) }
        repository.updateTag("status-1", "ready", true)
        assertEquals(listOf(id), ids(repository.project("global").first { it.key == TaskScopes.tag("status-1") }))
    }

    @Test fun hiddenDefaultColumnDoesNotPreventOrdinaryCreationAndReenableRestoresPreference() = runBlocking {
        repository.setDefaultColumn("global", TaskScopes.tags("status"), TaskScopes.tag("status-1"))
        repository.updateTag("status-1", "ready", false)
        val id = add()
        assertEquals(setOf("status-0"), assigned(id))
        assertEquals(TaskScopes.tag("status-1"), store.value.configurations.single().defaultColumnKey)
        repository.updateTag("status-1", "ready", true)
        assertEquals(setOf("status-1"), assigned(add()))
    }

    @Test fun changingClassificationAndSortingPreservesAllSavedConfigurationAndOrders() = runBlocking {
        add("Z"); add("A")
        val columns = store.value.columns; val orders = store.value.orders
        repository.classifyBoard("global", TaskScopes.DATES)
        repository.setSort("global", TaskSort.TITLE)
        repository.classifyBoard("global", TaskScopes.tags("status"))
        assertEquals(columns, store.value.columns)
        assertEquals(orders, store.value.orders)
        assertEquals(listOf("A", "Z"), repository.project("global").first().tasks.map { it.task.title })
        repository.setSort("global", TaskSort.MANUAL)
        assertEquals(listOf("Z", "A"), repository.project("global").first().tasks.map { it.task.title })
    }

    @Test fun multiSelectDragDeduplicatesTargetAndDoesNotTouchOtherColumnsOrBoards() = runBlocking {
        repository.classifyBoard("global", TaskScopes.tags("category"))
        val a = add("A", setOf("category-0", "category-1", "category-2"))
        val b = add("B", setOf("category-1"))
        val board = repository.createBoard("Other", TaskScopes.tags("category"))
        repository.batch(setOf(a), listOf(TaskBatchOperation.AddToBoard(board)))
        val unrelatedOrders = store.value.orders.filter { it.columnKey == TaskScopes.tag("category-2") || it.boardId == board }.toSet()
        repository.drop(TaskDrop(a, "global", TaskScopes.tags("category"), TaskScopes.tag("category-0"), TaskScopes.tag("category-1"), b))
        val target = repository.project("global").first { it.key == TaskScopes.tag("category-1") }
        assertEquals(listOf(a, b), ids(target))
        assertEquals(setOf("category-1", "category-2"), assigned(a, "category"))
        assertEquals(unrelatedOrders, store.value.orders.filter { it.columnKey == TaskScopes.tag("category-2") || it.boardId == board }.toSet())
        repository.drop(TaskDrop(a, "global", TaskScopes.tags("category"), TaskScopes.tag("category-1"), TaskScopes.FALLBACK))
        assertTrue(assigned(a, "category").isEmpty())
    }

    @Test fun automaticSortingRejectsSameColumnDragButAllowsCrossColumnClassification() = runBlocking {
        val a = add("A"); add("B")
        repository.setSort("global", TaskSort.TITLE)
        val before = store.value
        fails { repository.drop(TaskDrop(a, "global", TaskScopes.tags("status"), TaskScopes.tag("status-0"), TaskScopes.tag("status-0"))) }
        assertEquals(before, store.value)
        repository.drop(TaskDrop(a, "global", TaskScopes.tags("status"), TaskScopes.tag("status-0"), TaskScopes.tag("status-1")))
        assertEquals(setOf("status-1"), assigned(a))
        assertEquals(before.orders, store.value.orders)
    }

    @Test fun creationUnderAutomaticSortKeepsManualOrderAndAppendsNewTaskAtBottom() = runBlocking {
        val z = add("Z"); val a = add("A")
        repository.setSort("global", TaskSort.TITLE)
        val b = add("B")
        assertEquals(listOf(a, b, z), ids(repository.project("global").first()))
        repository.setSort("global", TaskSort.MANUAL)
        assertEquals(listOf(z, a, b), ids(repository.project("global").first()))
    }

    @Test fun highlightReordersOnlyItsPartitionAndDoesNotPersistHighlightOrChangeDue() = runBlocking {
        val a = add("A"); val b = add("B"); val c = add("C"); val d = add("D")
        val due = time.input(time.today())
        repository.batch(setOf(b, d), listOf(TaskBatchOperation.SetDue(due, true)))
        val old = store.value
        val highlighted = repository.project("global", highlight = DateHighlight.Today).first()
        assertEquals(listOf(b, d, a, c), ids(highlighted))
        assertEquals(old, store.value)
        millis += 1000
        repository.drop(TaskDrop(d, "global", TaskScopes.tags("status"), TaskScopes.tag("status-0"), TaskScopes.tag("status-0"), b, DateHighlight.Today))
        assertEquals(listOf(a, d, c, b), ids(repository.project("global").first()))
        assertEquals(old.tasks, store.value.tasks) // Sorting never touches modified time or deadline.
        val before = store.value
        fails { repository.drop(TaskDrop(d, "global", TaskScopes.tags("status"), TaskScopes.tag("status-0"), TaskScopes.tag("status-0"), a, DateHighlight.Today)) }
        assertEquals(before, store.value)
    }

    @Test fun dateDragPreservesLocalClockAndDateOnlyUses2359AndUndatedClears() = runBlocking {
        zone = ZoneId.of("America/New_York")
        repository.classifyBoard("global", TaskScopes.DATES)
        val sourceDate = LocalDate.parse("2026-03-07"); val targetDate = sourceDate.plusDays(1)
        val id = repository.create(NewTask("Timed", dueAtUtcMillis = time.input(sourceDate, LocalTime.of(9, 15))))
        repository.drop(TaskDrop(id, "global", TaskScopes.DATES, TaskScopes.date(sourceDate), TaskScopes.date(targetDate)))
        assertEquals(time.input(targetDate, LocalTime.of(9, 15)), store.value.tasks.getValue(id).dueAtUtcMillis)
        val only = repository.create(NewTask("Date", dueAtUtcMillis = time.input(sourceDate), dueDateOnly = true))
        repository.drop(TaskDrop(only, "global", TaskScopes.DATES, TaskScopes.date(sourceDate), TaskScopes.date(targetDate)))
        assertEquals(time.input(targetDate), store.value.tasks.getValue(only).dueAtUtcMillis)
        assertTrue(store.value.tasks.getValue(only).dueDateOnly)
        repository.drop(TaskDrop(only, "global", TaskScopes.DATES, TaskScopes.date(targetDate), TaskScopes.UNDATED))
        assertNull(store.value.tasks.getValue(only).dueAtUtcMillis)
        assertFalse(store.value.tasks.getValue(only).dueDateOnly)
    }

    @Test fun groupDeletionRequiresReclassifyingActiveBoardsAndDoesNotDeleteTasks() = runBlocking {
        val id = add(tags = setOf("category-0"))
        repository.classifyBoard("global", TaskScopes.tags("category"))
        fails { repository.deleteGroup("category") }
        repository.classifyBoard("global", TaskScopes.DATES)
        repository.deleteGroup("category")
        assertTrue(id in store.value.tasks)
        assertTrue(assigned(id, "category").isEmpty())
        assertFalse("category" in store.value.groups)
    }

    @Test fun referencesValidateAvailabilityCardinalityAndKeepPermanentDeletionPlaceholder() = runBlocking {
        val id = add()
        val note = ObjectIdentity(ObjectKinds.NOTE, "1")
        repository.setLinks(id, listOf(TaskLinkInput(note, TaskLinkRoles.DESCRIPTION), TaskLinkInput(note, TaskLinkRoles.MATERIAL)))
        assertEquals(2, repository.referencesTo(note).size)
        val before = store.value
        fails { repository.setLinks(id, listOf(TaskLinkInput(note, TaskLinkRoles.DESCRIPTION), TaskLinkInput(note.copy(id = "2"), TaskLinkRoles.DESCRIPTION))) }
        assertEquals(before, store.value)
        availability = TargetAvailability.IN_TRASH
        fails { repository.setLinks(id, listOf(TaskLinkInput(note.copy(id = "2"), TaskLinkRoles.MATERIAL))) }
        repository.setLinks(id, listOf(TaskLinkInput(note, TaskLinkRoles.MATERIAL)))
        repository.invalidate(note)
        assertTrue(repository.referencesTo(note).all { it.invalidated })
        availability = TargetAvailability.ACTIVE
        assertEquals(TargetAvailability.MISSING, resolvers.resolve(repository.referencesTo(note).first()).availability)
        repository.setLinks(id, listOf(TaskLinkInput(note, TaskLinkRoles.MATERIAL)))
        assertTrue(repository.referencesTo(note).single().invalidated)
        repository.reconnectLink(id, repository.referencesTo(note).single().id, note)
        assertFalse(repository.referencesTo(note).single().invalidated)
        assertEquals(TargetAvailability.UNSUPPORTED, resolvers.resolve(ObjectIdentity("attachment.v99", "1")).availability)
    }

    @Test fun purgeTrashedBeforeRemovesOnlyExpiredTrashedTasksAndTheirRelations() = runBlocking {
        val old = add("Old"); val recent = add("Recent"); val live = add("Live")
        millis = 1_000; repository.delete(setOf(old))
        millis = 5_000; repository.delete(setOf(recent))
        assertEquals(0, repository.purgeTrashedBefore(999))
        assertEquals(1, repository.purgeTrashedBefore(1_000))
        assertNull(store.value.tasks[old])
        assertTrue(store.value.assignments.none { it.taskId == old })
        assertTrue(store.value.memberships.none { it.taskId == old })
        assertTrue(store.value.orders.none { it.taskId == old })
        assertNotNull(store.value.tasks[recent]); assertNotNull(store.value.tasks[live])
        assertEquals(1, repository.purgeTrashedBefore(Long.MAX_VALUE))
        assertNull(store.value.tasks[recent]); assertNotNull(store.value.tasks[live])
    }
}
