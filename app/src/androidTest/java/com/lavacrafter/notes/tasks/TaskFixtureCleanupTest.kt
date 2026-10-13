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
