// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.data.tasks.*
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class FolderTrashDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: AppDatabase
    private lateinit var files: NoteContentFileStore
    private lateinit var fileRoot: File
    private lateinit var library: LibraryRepository
    private lateinit var tasks: TaskRepository
    @Before fun before() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).addCallback(object : androidx.room.RoomDatabase.Callback() {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) { TaskSchema.initialize(db) }
        }).build()
        fileRoot = File(context.cacheDir, "folder-trash-${UUID.randomUUID()}")
        files = NoteContentFileStore(context, fileRoot)
        library = LibraryRepository(db.noteDao(), files, AppPreferences(context), db, TaskTargetLifecycle(db))
        tasks = TaskRepository(RoomTaskStore(db), targets = libraryTargetResolvers(db.noteDao()))
    }
    @After fun after() { db.close(); fileRoot.deleteRecursively() }

    @Test fun treeRestoreAndExtractionPreservePriorTrashAndPermanentDeletionInvalidatesOnlyRemainingTargets() = runBlocking {
        val root = db.noteDao().insertFolder(FolderEntity(name = "Root"))
        val child = db.noteDao().insertFolder(FolderEntity(name = "Child", parentId = root))
        val extracted = library.createNote("Extracted", child)
        val previous = library.createNote("Previously deleted", child)
        library.deleteNote(requireNotNull(db.noteDao().getNoteById(previous)))
        val previousState = db.noteDao().getNoteById(previous)
        val noteTarget = requireNotNull(library.noteIdentity(extracted))
        val folderTarget = ObjectIdentity(ObjectKinds.FOLDER, requireNotNull(db.noteDao().getFolderById(child)).uuid)
        val taskId = tasks.create(NewTask("Links", links = listOf(TaskLinkInput(noteTarget, TaskLinkRoles.DESCRIPTION), TaskLinkInput(folderTarget, TaskLinkRoles.MATERIAL))))
        library.deleteFolderSubtree(root)
        assertEquals(previousState, db.noteDao().getNoteById(previous))
        assertTrue(files.noteDir(extracted).exists())
        library.restoreNote(requireNotNull(db.noteDao().getNoteById(extracted)), null)
        library.restoreFolderSubtree(root)
        assertEquals(previousState, db.noteDao().getNoteById(previous))
        assertNull(db.noteDao().getFolderById(child)?.deletedAt)
        library.deleteFolderSubtree(root)
        library.permanentlyDeleteFolderSubtree(root)
        assertNotNull(db.noteDao().getNoteById(extracted))
        assertTrue(files.noteDir(extracted).exists())
        assertNull(db.noteDao().getNoteById(previous))
        assertFalse(files.noteDir(previous).exists())
        assertTrue(taskId in tasks.snapshot().tasks)
        assertFalse(tasks.referencesTo(noteTarget).single().invalidated)
        assertTrue(tasks.referencesTo(folderTarget).single().invalidated)
    }

    @Test fun relationStoreFailureRollsBackMetadataAndReferencesBeforeAnyFileCleanup() = runBlocking {
        val root = db.noteDao().insertFolder(FolderEntity(name = "Root"))
        val note = library.createNote("Linked", root)
        val target = requireNotNull(library.noteIdentity(note))
        tasks.create(NewTask("Task", links = listOf(TaskLinkInput(target, TaskLinkRoles.MATERIAL))))
        library.deleteFolderSubtree(root)
        val before = tasks.snapshot()
        val failing = LibraryRepository(db.noteDao(), files, AppPreferences(context), db, object : TargetLifecycle {
            override suspend fun invalidate(target: ObjectIdentity) {
                TaskTargetLifecycle(db).invalidate(target)
                error("Injected invalidation failure")
            }
        })
        assertTrue(runCatching { failing.permanentlyDeleteFolderSubtree(root) }.isFailure)
        assertEquals(before, tasks.snapshot())
        assertNotNull(db.noteDao().getFolderById(root))
        assertNotNull(db.noteDao().getNoteById(note))
        assertTrue(files.noteDir(note).exists())
    }

    @Test fun restoredWorkspaceRetainsTrashTabThenRestoresItAndOnlyClosesPermanentlyRemovedIdentity() = runBlocking {
        val root = db.noteDao().insertFolder(FolderEntity(name = "Root"))
        val inside = library.createNote("Inside", root)
        val outside = library.createNote("Outside", null)
        val controller = com.lavacrafter.notes.workspace.WorkspaceController()
        controller.createNewTab(inside)
        controller.createNewTab(outside)
        val workspace = controller.state
        val workspaceRepository = com.lavacrafter.notes.workspace.WorkspaceRepository(db.workspaceDao())
        workspaceRepository.save(workspace)
        library.deleteFolderSubtree(root)
        val store = androidx.lifecycle.ViewModelStore()
        val viewModel = withContext(Dispatchers.Main) {
            com.lavacrafter.notes.workspace.WorkspaceViewModel(db.noteDao(), AppPreferences(context), workspaceRepository,
                MathPageStateStore(NoteContentRepository(context, com.lavacrafter.notes.manager.StrokeManager()), workspaceRepository))
                .also { store.put("workspace", it) }
        }
        try {
            withTimeout(10_000) { viewModel.catalogWorkspaces.first { states -> states.any { it.workspaceId == workspace.workspaceId } } }
            withContext(Dispatchers.Main) { viewModel.activateWorkspace(workspace.workspaceId) }
            val tab = viewModel.state.value.tabs.values.first { it.noteId == inside }
            assertEquals(com.lavacrafter.notes.workspace.WorkspaceTabAvailability.InTrash, tab.availability)
            assertEquals(com.lavacrafter.notes.workspace.OpenNoteResult.Unavailable,
                withContext(Dispatchers.Main) { viewModel.openNote(inside) })
            assertTrue(tab.tabId in viewModel.state.value.tabs)
            library.restoreFolderSubtree(root)
            withTimeout(10_000) { viewModel.state.first { it.tabs[tab.tabId]?.availability == com.lavacrafter.notes.workspace.WorkspaceTabAvailability.Available } }
            assertEquals(2, viewModel.state.value.tabs.size)
            library.deleteFolderSubtree(root)
            library.permanentlyDeleteFolderSubtree(root)
            withTimeout(10_000) { viewModel.state.first { tab.tabId !in it.tabs } }
            assertEquals(listOf(outside), viewModel.state.value.tabs.values.map { it.noteId })
        } finally {
            withContext(Dispatchers.Main) { store.clear() }
        }
    }
}
