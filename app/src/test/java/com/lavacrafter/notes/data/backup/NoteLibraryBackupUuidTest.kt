// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.lavacrafter.notes.data.backup

import androidx.room.Room
import androidx.room.RoomDatabase
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.tasks.RoomTaskStore
import com.lavacrafter.notes.data.tasks.TaskSchema
import com.lavacrafter.notes.data.tasks.TaskTargetLifecycle
import com.lavacrafter.notes.data.tasks.libraryTargetResolvers
import com.lavacrafter.notes.references.ObjectIdentity
import com.lavacrafter.notes.references.ObjectKinds
import com.lavacrafter.notes.references.TargetAvailability
import com.lavacrafter.notes.tasks.domain.NewTask
import com.lavacrafter.notes.tasks.domain.TaskLinkInput
import com.lavacrafter.notes.tasks.domain.TaskLinkRoles
import com.lavacrafter.notes.tasks.domain.TaskRepository
import com.lavacrafter.notes.tasks.editor.EditorCommit
import com.lavacrafter.notes.tasks.editor.EditorLink
import com.lavacrafter.notes.tasks.editor.TaskEditValues
import com.lavacrafter.notes.tasks.editor.TaskEditorSession
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Manifest version 4: note and folder UUIDs, and task references across backups of every version. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteLibraryBackupUuidTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var source: AppDatabase
    private lateinit var target: AppDatabase
    private lateinit var sourceRoot: File
    private lateinit var targetRoot: File

    private fun database() = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
        .addCallback(object : RoomDatabase.Callback() {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) { TaskSchema.initialize(db) }
        }).allowMainThreadQueries().build()

    @Before fun setUp() {
        source = database(); target = database()
        sourceRoot = Files.createTempDirectory("uuid-backup-source").toFile()
        targetRoot = Files.createTempDirectory("uuid-backup-target").toFile()
    }

    @After fun tearDown() {
        source.close(); target.close(); sourceRoot.deleteRecursively(); targetRoot.deleteRecursively()
    }

    private fun service(db: AppDatabase, root: File) = NoteLibraryBackupService(context, db, NoteContentFileStore(context, root))
    private suspend fun export(db: AppDatabase = source, root: File = sourceRoot) =
        ByteArrayOutputStream().also { service(db, root).exportTo(it) }.toByteArray()
    private suspend fun import(bytes: ByteArray, db: AppDatabase = target, root: File = targetRoot) =
        service(db, root).importFrom(ByteArrayInputStream(bytes))
    private fun tasks(db: AppDatabase) = TaskRepository(RoomTaskStore(db), targets = libraryTargetResolvers(db.noteDao()))

    private fun manifest(bytes: ByteArray): NoteLibraryBackupManifest = ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        generateSequence { zip.nextEntry }.first { it.name == NOTE_LIBRARY_BACKUP_MANIFEST_ENTRY }
        ProtoBuf.decodeFromByteArray(NoteLibraryBackupManifest.serializer(), zip.readBytes())
    }

    private fun rewrite(bytes: ByteArray, change: (NoteLibraryBackupManifest) -> NoteLibraryBackupManifest): ByteArray =
        ByteArrayOutputStream().also { output ->
            ZipOutputStream(output).use { zip ->
                ZipInputStream(ByteArrayInputStream(bytes)).use { input ->
                    generateSequence { input.nextEntry }.forEach { entry ->
                        zip.putNextEntry(ZipEntry(entry.name))
                        val content = input.readBytes()
                        zip.write(if (entry.name != NOTE_LIBRARY_BACKUP_MANIFEST_ENTRY) content else
                            ProtoBuf.encodeToByteArray(NoteLibraryBackupManifest.serializer(),
                                change(ProtoBuf.decodeFromByteArray(NoteLibraryBackupManifest.serializer(), content))))
                        zip.closeEntry()
                    }
                }
            }
        }.toByteArray()

    private data class Fixture(val folder: FolderEntity, val note: NoteEntity, val trashed: NoteEntity, val taskId: String)

    /** A folder with a note, a note in Trash, and a task linking the note and the folder and an invalidated link. */
    private suspend fun fixture(): Fixture {
        val dao = source.noteDao()
        val folder = dao.getFolderById(dao.insertFolder(FolderEntity(name = "Folder")))!!
        val note = dao.getNoteById(dao.insertNote(NoteEntity(title = "Note", folderId = folder.id)))!!
        val trashed = dao.getNoteById(dao.insertNote(NoteEntity(title = "Trashed", folderId = null, deletedAt = 5)))!!
        val task = tasks(source).create(NewTask("Task", links = listOf(
            TaskLinkInput(ObjectIdentity(ObjectKinds.NOTE, note.uuid), TaskLinkRoles.DESCRIPTION),
            TaskLinkInput(ObjectIdentity(ObjectKinds.FOLDER, folder.uuid), TaskLinkRoles.MATERIAL),
        )))
        // A reference whose note was deleted for good.
        RoomTaskStore(source).transaction { state ->
            state.copy(references = state.references + com.lavacrafter.notes.references.ObjectReference("gone",
                ObjectIdentity(ObjectKinds.TASK, task), ObjectIdentity(ObjectKinds.NOTE, "0d4a6a4e-6f38-4f0e-9b1e-8d8f7c7d2a11"),
                TaskLinkRoles.MATERIAL, invalidated = true)) to Unit
        }
        return Fixture(folder, note, trashed, task)
    }

    @Test fun version4CarriesUuidsAndArchiveLocalReferences() = runBlocking {
        val fixture = fixture()
        val archived = manifest(export())
        assertEquals(4, archived.version)
        assertEquals(fixture.folder.uuid, archived.folders.single().uuid)
        assertEquals(setOf(fixture.note.uuid, fixture.trashed.uuid), archived.notes.map { it.uuid }.toSet())
        // Inside the archive an exported object is named by its archive ID, as in every earlier version.
        val references = archived.taskLibrary!!.references.associateBy { it.role to it.invalidated }
        assertEquals(ArchivedObjectIdentity(ObjectKinds.LEGACY_NOTE, fixture.note.id.toString()),
            references.getValue(TaskLinkRoles.DESCRIPTION to false).target)
        assertEquals(ArchivedObjectIdentity(ObjectKinds.LEGACY_FOLDER, fixture.folder.id.toString()),
            references.getValue(TaskLinkRoles.MATERIAL to false).target)
        assertEquals(ObjectKinds.NOTE, references.getValue(TaskLinkRoles.MATERIAL to true).target.kind)
    }

    @Test fun importKeepsUuidsAndReferencesResolveToTheImportedObjects() = runBlocking {
        val fixture = fixture()
        import(export())
        val dao = target.noteDao()
        val note = dao.getNoteByUuid(fixture.note.uuid)!!
        val folder = dao.getFolderByUuid(fixture.folder.uuid)!!
        assertEquals("Note", note.title)
        assertEquals(folder.id, note.folderId)
        assertEquals(5L, dao.getNoteByUuid(fixture.trashed.uuid)!!.deletedAt)
        val references = tasks(target).snapshot().references
        val resolvers = libraryTargetResolvers(dao)
        val description = references.single { it.role == TaskLinkRoles.DESCRIPTION }
        assertEquals(ObjectIdentity(ObjectKinds.NOTE, note.uuid), description.target)
        assertEquals(ObjectIdentity(ObjectKinds.FOLDER, folder.uuid), references.single { it.role == TaskLinkRoles.MATERIAL && !it.invalidated }.target)
        assertEquals(TargetAvailability.ACTIVE, resolvers.resolve(description).availability)
        assertEquals(TargetAvailability.MISSING, resolvers.resolve(references.single { it.invalidated }).availability)
        // And the imported library exports again as it was.
        val again = manifest(export(target, targetRoot))
        assertEquals(manifest(export()).notes.map { it.uuid }.toSet(), again.notes.map { it.uuid }.toSet())
    }

    @Test fun importingTheSameBackupTwiceGivesTwoCopiesWithTheirOwnUuids() = runBlocking {
        val fixture = fixture()
        val bytes = export()
        import(bytes)
        import(bytes)
        val dao = target.noteDao()
        val notes = dao.getAllNotesSnapshot()
        val folders = dao.getAllFoldersSnapshot()
        assertEquals(4, notes.size)
        assertEquals(2, folders.size)
        assertEquals(4, notes.map { it.uuid }.toSet().size)
        assertEquals(2, folders.map { it.uuid }.toSet().size)
        // The first import keeps the originals; the second one's references follow its own copies.
        assertEquals(1, notes.count { it.uuid == fixture.note.uuid })
        val descriptions = tasks(target).snapshot().references.filter { it.role == TaskLinkRoles.DESCRIPTION }.map { it.target.id }
        assertEquals(2, descriptions.toSet().size)
        assertTrue(descriptions.all { uuid -> notes.any { it.uuid == uuid && it.title == "Note" } })
        val copiesInFolders = notes.filter { it.title == "Note" }.map { note -> folders.single { it.id == note.folderId }.uuid }
        assertEquals(2, copiesInFolders.toSet().size)
    }

    @Test fun aVersion3BackupGetsNewUuidsAndItsReferencesMoveToThem() = runBlocking {
        fixture()
        val version3 = rewrite(export()) { manifest ->
            manifest.copy(version = 3, folders = manifest.folders.map { it.copy(uuid = null) }, notes = manifest.notes.map { it.copy(uuid = null) },
                // Version 3 wrote every reference with the legacy kinds.
                taskLibrary = manifest.taskLibrary!!.copy(references = manifest.taskLibrary!!.references.map {
                    if (it.target.kind == ObjectKinds.NOTE) it.copy(target = ArchivedObjectIdentity(ObjectKinds.LEGACY_NOTE, "77")) else it
                }))
        }
        import(version3)
        val dao = target.noteDao()
        val note = dao.getAllNotesSnapshot().single { it.title == "Note" }
        val folder = dao.getAllFoldersSnapshot().single()
        val references = tasks(target).snapshot().references
        assertEquals(ObjectIdentity(ObjectKinds.NOTE, note.uuid), references.single { it.role == TaskLinkRoles.DESCRIPTION }.target)
        assertEquals(ObjectIdentity(ObjectKinds.FOLDER, folder.uuid), references.single { it.role == TaskLinkRoles.MATERIAL && !it.invalidated }.target)
        val invalidated = references.single { it.invalidated }
        assertEquals(ObjectKinds.LEGACY_NOTE, invalidated.target.kind)
        assertTrue(invalidated.target.id.startsWith("missing:"))
    }

    @Test fun archivedUuidsThatAreTakenOrMalformedAreReplaced() = runBlocking {
        val fixture = fixture()
        val local = target.noteDao().getNoteById(target.noteDao().insertNote(NoteEntity(title = "Local", folderId = null, uuid = fixture.note.uuid)))!!
        val bytes = rewrite(export()) { manifest ->
            manifest.copy(notes = manifest.notes.map { if (it.title == "Trashed") it.copy(uuid = "NOT-A-UUID") else it })
        }
        import(bytes)
        val dao = target.noteDao()
        assertEquals(local, dao.getNoteByUuid(fixture.note.uuid))
        val imported = dao.getAllNotesSnapshot().filter { it.id != local.id }
        assertEquals(2, imported.size)
        imported.forEach { assertEquals(it.uuid, java.util.UUID.fromString(it.uuid).toString()) }
        assertTrue(imported.none { it.uuid == fixture.note.uuid || it.uuid == "NOT-A-UUID" })
        // The task follows the imported copy, not the local note that already had the UUID.
        val description = tasks(target).snapshot().references.single { it.role == TaskLinkRoles.DESCRIPTION }
        assertNotEquals(fixture.note.uuid, description.target.id)
        assertEquals("Note", dao.getNoteByUuid(description.target.id)!!.title)
    }

    @Test fun aNoteRestoredAfterItWasDeletedForGoodGetsANewUuidAndCanBeLinkedAgain() = runBlocking {
        val fixture = fixture()
        val bytes = export()
        // Deleted for good, as the library does it: the task's link to the note is invalidated and stays so.
        source.noteDao().deleteNote(fixture.note)
        TaskTargetLifecycle(source).invalidate(ObjectIdentity(ObjectKinds.NOTE, fixture.note.uuid))
        import(bytes, source, sourceRoot)
        // A new UUID: the invalidated link must not name a live note again (the editor would then take it as
        // already linked and adding the note to the materials would do nothing).
        val restored = source.noteDao().getAllNotesSnapshot().single { it.title == "Note" }
        assertNotEquals(fixture.note.uuid, restored.uuid)
        // The task's description can be reconnected to the restored note.
        val repository = tasks(source)
        val base = TaskEditValues.from(repository.snapshot(), fixture.taskId)
        assertTrue(base.links.single { it.role == TaskLinkRoles.DESCRIPTION }.invalidated)
        val relinked = base.copy(links = base.links.filterNot { it.role == TaskLinkRoles.DESCRIPTION } +
            EditorLink(target = ObjectIdentity(ObjectKinds.NOTE, restored.uuid), role = TaskLinkRoles.DESCRIPTION))
        assertTrue(repository.saveEditor(TaskEditorSession("relink", fixture.taskId, "creation", baseline = base, value = relinked)) is EditorCommit.Saved)
        val description = repository.snapshot().references.single { it.source.id == fixture.taskId && it.role == TaskLinkRoles.DESCRIPTION }
        assertEquals(TargetAvailability.ACTIVE, libraryTargetResolvers(source.noteDao()).resolve(description).availability)
    }

    @Test fun aNewerManifestVersionIsRefused() = runBlocking {
        fixture()
        val bytes = rewrite(export()) { it.copy(version = NOTE_LIBRARY_BACKUP_VERSION + 1) }
        assertTrue(runCatching { import(bytes) }.isFailure)
        assertTrue(target.noteDao().getAllNotesSnapshot().isEmpty())
    }
}
