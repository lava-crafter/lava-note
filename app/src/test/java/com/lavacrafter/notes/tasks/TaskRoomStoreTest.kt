// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.tasks.TaskSchema
import com.lavacrafter.notes.data.tasks.RoomTaskStore
import com.lavacrafter.notes.references.TargetResolvers
import com.lavacrafter.notes.tasks.domain.*
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TaskRoomStoreTest {
    private lateinit var database: AppDatabase
    private lateinit var store: RoomTaskStore

    @Before fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), AppDatabase::class.java,
        ).addCallback(object : androidx.room.RoomDatabase.Callback() {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                TaskSchema.initialize(db)
            }
        }).allowMainThreadQueries().build()
        store = RoomTaskStore(database)
    }

    @After fun tearDown() = database.close()

    @Test fun snapshotMapsTaskFieldsAndReferencesAndTransactionRollsBack() = runBlocking {
        store.snapshot()
        val task = TaskRecord("task", "Title", 10, 11, description = "**body**",
            descriptionFormat = TextFormat.MARKDOWN, dueAtUtcMillis = 42, dueDateOnly = true,
            hasCompletionHistory = true)
        val reference = com.lavacrafter.notes.references.ObjectReference(
            "ref", com.lavacrafter.notes.references.ObjectIdentity("task.v1", "task"),
            com.lavacrafter.notes.references.ObjectIdentity("note.v1", "7"), "material", false,
        )
        store.transaction { before -> before.copy(tasks = mapOf(task.id to task), references = setOf(reference)) to Unit }
        assertEquals(task, store.snapshot().tasks.getValue("task"))
        assertEquals(setOf(reference), store.snapshot().references)

        val failure = runCatching {
            store.transaction { before ->
                val changed = task.copy(title = "must roll back")
                before.copy(tasks = mapOf(changed.id to changed),
                    groups = before.groups + ("duplicate-a" to TagGroup("duplicate-a", "duplicate", TagSelection.SINGLE)) +
                        ("duplicate-b" to TagGroup("duplicate-b", " duplicate ", TagSelection.SINGLE))) to Unit
            }
        }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(task, store.snapshot().tasks.getValue("task"))
        assertFalse(store.snapshot().groups.containsKey("duplicate-a"))
    }

    @Test fun remindersAndDueReminderLeadRoundTripThroughInsertUpdateAndDelete() = runBlocking {
        val task = TaskRecord("task", "Title", 10, 11, dueAtUtcMillis = 42, dueReminderLeadMinutes = 15)
        val off = TaskRecord("off", "Off", 10, 11, dueReminderLeadMinutes = DueReminder.OFF)
        val a = TaskReminder("a", "task", 100, "First")
        val b = TaskReminder("b", "task", 200)
        store.transaction { it.copy(tasks = mapOf(task.id to task, off.id to off), reminders = mapOf("a" to a, "b" to b)) to Unit }
        assertEquals(mapOf("a" to a, "b" to b), store.snapshot().reminders)
        assertEquals(15, store.snapshot().tasks.getValue("task").dueReminderLeadMinutes)
        assertEquals(DueReminder.OFF, store.snapshot().tasks.getValue("off").dueReminderLeadMinutes)

        val moved = a.copy(atUtcMillis = 150, message = "Moved")
        store.transaction { it.copy(tasks = it.tasks + ("task" to task.copy(dueReminderLeadMinutes = null)),
            reminders = mapOf("a" to moved)) to Unit }
        assertEquals(mapOf("a" to moved), store.snapshot().reminders)
        assertNull(store.snapshot().tasks.getValue("task").dueReminderLeadMinutes)
    }

    @Test fun observeEmitsWhenOnlyRemindersChange() = runBlocking {
        val task = TaskRecord("task", "Title", 10, 11)
        store.transaction { it.copy(tasks = mapOf(task.id to task)) to Unit }
        val subscribed = kotlinx.coroutines.CompletableDeferred<Unit>()
        val changed = async(kotlinx.coroutines.Dispatchers.Default) {
            store.observe().onEach { if (it.reminders.isEmpty()) subscribed.complete(Unit) }.first { it.reminders.isNotEmpty() }
        }
        subscribed.await()
        store.transaction { it.copy(reminders = mapOf("r" to TaskReminder("r", "task", 1))) to Unit }
        assertEquals(setOf("r"), withTimeout(10_000) { changed.await() }.reminders.keys)
    }

    @Test fun tagsAndGroupsKeepTheirOrderWhateverChangesAboutThem() = runBlocking {
        val repository = TaskRepository(store, targets = TargetResolvers(emptyList()))
        // A name another row gives up is taken by deleting and inserting the row, which gives it the last row number.
        store.transaction { before ->
            val (ideas, ready) = before.tags.getValue("status-0") to before.tags.getValue("status-1")
            val (status, category) = before.groups.getValue("status") to before.groups.getValue("category")
            before.copy(
                tags = before.tags + (ideas.id to ideas.copy(name = ready.name)) + (ready.id to ready.copy(name = ideas.name)),
                groups = before.groups + (status.id to status.copy(name = category.name)) + (category.id to category.copy(name = status.name)),
            ) to Unit
        }
        repository.updateTag("category-3", "renamed", enabled = false)
        val initial = TaskDefaults.snapshot()
        assertEquals(initial.tags.keys.toList(), store.snapshot().tags.keys.toList())
        assertEquals(initial.groups.keys.toList(), store.snapshot().groups.keys.toList())

        val name = store.snapshot().tags.getValue("category-0").name
        repository.deleteTag("category-0")
        val again = repository.createTag("category", name)
        val status = repository.createTag("status", "waiting")
        val group = repository.createGroup("Course", TagSelection.SINGLE)
        assertEquals((initial.tags.keys - "category-0").toList() + again + status, store.snapshot().tags.keys.toList())
        assertEquals(initial.groups.keys.toList() + group, store.snapshot().groups.keys.toList())
    }

    @Test fun observeEmitsWhenOnlyTheOrderOfTagsChanges() = runBlocking {
        val subscribed = kotlinx.coroutines.CompletableDeferred<Unit>()
        val changed = async(kotlinx.coroutines.Dispatchers.Default) {
            store.observe().onEach { subscribed.complete(Unit) }.first { it.tags.keys.first() == "status-1" }
        }
        subscribed.await()
        store.transaction { before ->
            before.copy(tags = before.tags + listOf("status-0" to 1L, "status-1" to 0L).map { (id, position) -> id to before.tags.getValue(id).copy(position = position) }) to Unit
        }
        assertEquals(listOf("status-1", "status-0", "status-2"), withTimeout(10_000) { changed.await() }.tags.keys.take(3))
    }
}
