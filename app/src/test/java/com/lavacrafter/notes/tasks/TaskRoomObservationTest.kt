// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.room.Room
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.tasks.*
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.references.TargetResolvers
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24])
class TaskRoomObservationTest {
    @Test fun observedSnapshotsIncludeEditorAndConfigurationChangesAtomically() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java).addCallback(object : androidx.room.RoomDatabase.Callback() {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) { TaskSchema.initialize(db) }
        }).build()
        try {
            val repo = TaskRepository(RoomTaskStore(database), targets = TargetResolvers(emptyList()))
            assertEquals("global", withTimeout(5_000) { repo.observe().first().roles.globalBoardId })
            val changed = async(Dispatchers.Default) { withTimeout(5_000) { repo.observe().first { it.tasks.isNotEmpty() } } }
            val task = repo.create(NewTask("Observed"))
            val state = changed.await()
            assertEquals("Observed", state.tasks.getValue(task).title)
            assertTrue(state.tagsFor(task).any { it.id == state.roles.defaultTagId })
            repo.setSort("global", TaskSort.TITLE)
            assertEquals(TaskSort.TITLE, withTimeout(5_000) { repo.observe().first { it.boards.getValue("global").sort == TaskSort.TITLE } }.boards.getValue("global").sort)
        } finally { database.close() }
    }
}
