// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.room.Room
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.tasks.upgradeLegacyIdentity
import com.lavacrafter.notes.references.ObjectIdentity
import com.lavacrafter.notes.references.ObjectKinds
import com.lavacrafter.notes.tasks.domain.TaskLinkRoles
import com.lavacrafter.notes.tasks.editor.EditorLink
import com.lavacrafter.notes.tasks.editor.FileTaskDraftStore
import com.lavacrafter.notes.tasks.editor.TaskEditValues
import com.lavacrafter.notes.tasks.editor.TaskEditorSession
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.nio.file.Files

/** Drafts written before notes had UUIDs name them by local ID; reading one brings it up to date. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TaskDraftIdentityUpgradeTest {
    private val context = RuntimeEnvironment.getApplication()
    private val root = Files.createTempDirectory("task-draft-identities").toFile()
    private lateinit var database: AppDatabase
    private lateinit var note: NoteEntity
    private lateinit var folder: FolderEntity

    /** Writes like the version 10 app: no conversion. */
    private val legacyWriter = FileTaskDraftStore(root)
    private fun store() = FileTaskDraftStore(root, upgradeIdentity = { database.noteDao().upgradeLegacyIdentity(it) })

    @Before fun setUp() = runBlocking {
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val folderId = database.noteDao().insertFolder(FolderEntity(name = "Folder"))
        folder = database.noteDao().getFolderById(folderId)!!
        note = database.noteDao().getNoteById(database.noteDao().insertNote(NoteEntity(title = "Note", folderId = folderId)))!!
    }

    @After fun tearDown() {
        database.close()
        root.deleteRecursively()
    }

    private val legacyNote get() = ObjectIdentity(ObjectKinds.LEGACY_NOTE, note.id.toString())
    private val legacyFolder get() = ObjectIdentity(ObjectKinds.LEGACY_FOLDER, folder.id.toString())
    private val currentNote get() = ObjectIdentity(ObjectKinds.NOTE, note.uuid)
    private val currentFolder get() = ObjectIdentity(ObjectKinds.FOLDER, folder.uuid)
    private val missing = ObjectIdentity(ObjectKinds.LEGACY_NOTE, "404")

    @Test fun linksInValueAndBaselineAndThePrefillMoveToUuids() = runBlocking {
        val links = listOf(
            EditorLink("ref-1", legacyNote, TaskLinkRoles.DESCRIPTION),
            EditorLink("ref-2", legacyFolder, TaskLinkRoles.MATERIAL),
            EditorLink(target = missing, role = TaskLinkRoles.MATERIAL, invalidated = true),
            EditorLink(target = ObjectIdentity("attachment.future", "7"), role = "future.role"),
            // Invalidated when its note was deleted; the local ID now belongs to a live note, which must not take it over.
            EditorLink("ref-5", legacyNote, TaskLinkRoles.MATERIAL, invalidated = true),
        )
        legacyWriter.save(TaskEditorSession("session", "task", "creation", baseline = TaskEditValues(title = "Old", links = links),
            value = TaskEditValues(title = "Edited", links = links), revision = 3, prefillTarget = legacyNote))

        val restored = store().load("session")!!
        val expected = listOf(
            EditorLink("ref-1", currentNote, TaskLinkRoles.DESCRIPTION),
            EditorLink("ref-2", currentFolder, TaskLinkRoles.MATERIAL),
            // Invalidated links, missing objects and other kinds are left alone, as the database upgrade leaves them.
            links[2], links[3], links[4],
        )
        assertEquals(expected, restored.value.links)
        assertEquals(expected, restored.baseline!!.links)
        assertEquals(currentNote, restored.prefillTarget)
        assertEquals("Edited", restored.value.title)
        assertEquals(3L, restored.revision)
    }

    @Test fun anOldPrefilledDraftIsFoundFromTheTaskSidebarAgain() = runBlocking {
        legacyWriter.save(TaskEditorSession("from-sidebar", creationId = "creation", boardId = "board",
            value = TaskEditValues(title = "Unsaved", links = listOf(EditorLink(target = legacyNote, role = TaskLinkRoles.DESCRIPTION))),
            prefillTarget = legacyNote))
        // The sidebar now asks for the note's current identity.
        val recovered = store().recover(null, "board", currentNote)
        assertNotNull(recovered)
        assertEquals("from-sidebar", recovered!!.sessionId)
        assertEquals(currentNote, recovered.prefillTarget)
        assertEquals(currentNote, recovered.value.links.single().target)
    }

    @Test fun aDraftForADeletedNoteKeepsItsLegacyIdentity() = runBlocking {
        legacyWriter.save(TaskEditorSession("gone", creationId = "creation", boardId = "board",
            value = TaskEditValues(title = "Unsaved"), prefillTarget = missing))
        assertEquals(missing, store().load("gone")!!.prefillTarget)
        assertEquals("gone", store().recover(null, "board", missing)!!.sessionId)
    }
}
