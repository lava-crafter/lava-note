// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.data.tasks.TaskTargetLifecycle
import com.lavacrafter.notes.library.LibraryRepository
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertEquals

/** Opt-in cleanup of exact recorded fixtures when a previous acceptance run failed in teardown. */
class TaskFixtureCleanupTest {
    @Test fun removeOnlyRecordedPhase9Fixtures() = runBlocking {
        val input = InstrumentationRegistry.getArguments().getString("phase9FixtureSuffixes")
        assumeTrue(input != null)
        val suffixes = requireNotNull(input).split(',').also { values -> require(values.all { it.matches(Regex("[0-9a-f]{8}")) }) }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val container = com.lavacrafter.notes.app.AppContainer(context)
        val db = AppDatabase.getDatabase(context)
        val dao = db.noteDao()
        val library = LibraryRepository(dao, NoteContentFileStore(context), AppPreferences(context), db, TaskTargetLifecycle(db))
        suffixes.forEach { suffix ->
            val snapshot = container.taskRepository.snapshot()
            val boardIds = snapshot.boards.values.filter { it.name in setOf("Phase9 source $suffix", "Phase9 destination $suffix") }.map { it.id }
            val tasks = snapshot.tasks.values.filter { it.title in setOf("Phase4 task $suffix", "Phase9 new $suffix") }.map { it.id }.toSet()
            require(snapshot.memberships.filter { it.boardId in boardIds }.all { it.taskId in tasks })
            if (tasks.isNotEmpty()) { container.taskRepository.delete(tasks); container.taskRepository.permanentlyDelete(tasks) }
            boardIds.forEach { container.taskRepository.deleteBoard(it) }
            val folders = dao.getAllFoldersSnapshot()
            val root = folders.singleOrNull { it.name == "Phase4 folder $suffix" } ?: return@forEach
            val subtree = mutableSetOf(root.id)
            while (subtree.addAll(folders.filter { it.parentId in subtree }.map { it.id })) { }
            require(folders.filter { it.id in subtree }.all { it.name in setOf(root.name, "Level two $suffix", "Level three $suffix") })
            require(dao.getAllNotesSnapshot().filter { it.folderId in subtree }.all { it.title in setOf("Phase4 note $suffix", "Other $suffix", "Deep $suffix") })
            library.deleteFolderSubtree(root.id)
            library.permanentlyDeleteFolderSubtree(root.id)
            org.junit.Assert.assertNull(dao.getAllFoldersSnapshot().find { it.id == root.id })
        }
        Unit
    }
    @Test fun retryOnlyExplicitCommittedNoteFileCleanup() = runBlocking {
        val input = InstrumentationRegistry.getArguments().getString("phase9CommittedNoteIds")
        assumeTrue(input != null)
        val ids = requireNotNull(input).split(',').map { it.toLong().also { id -> require(id > 0) } }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = AppDatabase.getDatabase(context)
        ids.forEach { org.junit.Assert.assertNull(db.noteDao().getNoteById(it)) }
        LibraryRepository(db.noteDao(), NoteContentFileStore(context), AppPreferences(context), db, TaskTargetLifecycle(db)).cleanupCommittedNotes(ids)
        ids.forEach { org.junit.Assert.assertFalse(java.io.File(context.filesDir, "notes/$it").exists()) }
        Unit
    }
    @Test fun removeOnlyExplicitlyRecordedFailedFixtures() = runBlocking {
        val input = InstrumentationRegistry.getArguments().getString("phase4FixtureSuffixes")
        assumeTrue(input != null)
        val suffixes = requireNotNull(input).split(',').also { ids -> require(ids.all { it.matches(Regex("[0-9a-f]{8}")) }) }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = AppDatabase.getDatabase(context)
        val dao = db.noteDao()
        val library = LibraryRepository(dao, NoteContentFileStore(context), AppPreferences(context), db, TaskTargetLifecycle(db))
        val folders = dao.getAllFolders().first()
        suffixes.forEach { suffix ->
            val folder = folders.singleOrNull { it.name == "Phase4 folder $suffix" } ?: return@forEach
            val notes = dao.getNotesInFolder(folder.id).first()
            assertEquals(listOf("Phase4 note $suffix"), notes.map { it.title })
            library.deleteFolderSubtree(folder.id)
            library.permanentlyDeleteFolderSubtree(folder.id)
        }
        Unit
    }
}
