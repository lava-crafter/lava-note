// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.lavacrafter.notes.data.backup.NoteLibraryBackupService
import com.lavacrafter.notes.data.tasks.RoomTaskStore
import com.lavacrafter.notes.data.tasks.TaskSchema
import com.lavacrafter.notes.data.tasks.libraryTargetResolvers
import com.lavacrafter.notes.references.ObjectIdentity
import com.lavacrafter.notes.references.ObjectKinds
import com.lavacrafter.notes.references.TargetAvailability
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.util.UUID

/**
 * Room 10 -> 11 on a database the version 9 app wrote (the device-test fixture), with rows added the way version 10
 * stored them, then upgraded by the app's own migrations.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryUuidMigrationTest {
    private val context = RuntimeEnvironment.getApplication()
    private val name = "library-uuid-migration.db"
    private lateinit var database: AppDatabase

    @Before fun setUp() {
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name).apply { parentFile!!.mkdirs() }
        File(FIXTURE).copyTo(file)
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            assertEquals(9, db.version)
            // The fixture has folder 1 and note 1 in it, and references from tasks link, invalid and
            // description-link: two valid ones to note 1 and an invalidated one to note 999.
            db.execSQL("INSERT INTO folders (id, name, parentId, iconName, iconColor, deletedAt) VALUES (2, 'Child', 1, 'folder', '#1976D2', NULL)")
            db.execSQL("INSERT INTO folders (id, name, parentId, iconName, iconColor, deletedAt, deletionBatchId) VALUES (3, 'Trashed', NULL, 'folder', '#1976D2', 5, 'batch')")
            db.execSQL("INSERT INTO notes (id, title, folderId, createdAt, deletedAt, previewRevision) VALUES (2, 'In trash', 1, 1, 9, 0)")
            db.execSQL("INSERT INTO notes (id, title, folderId, createdAt, previewRevision) VALUES (3, 'Second', 2, 1, 0)")
            fun reference(id: String, kind: String, target: String, role: String = "material", invalidated: Int = 0) = db.execSQL(
                "INSERT INTO task_references VALUES (?, 'task.v1', 'link', ?, ?, ?, ?)", arrayOf<Any>(id, kind, target, role, invalidated))
            reference("trash-note", "note.v1", "2")
            reference("folder", "folder.v1", "2")
            reference("trash-folder", "folder.v1", "3")
            reference("dangling", "note.v1", "42")
            reference("dangling-folder", "folder.v1", "42")
            // Invalidated after note 3 was deleted; the ID belongs to a live note here, which must not take it over.
            reference("invalidated-live-id", "note.v1", "3", invalidated = 1)
            reference("not-a-number", "note.v1", "three")
        }
        database = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_9_10, AppDatabase.MIGRATION_10_11, AppDatabase.MIGRATION_11_12)
            .allowMainThreadQueries().build()
    }

    @After fun tearDown() {
        database.close()
        context.deleteDatabase(name)
    }

    @Test fun everyNoteAndFolderGetsItsOwnUuid() = runBlocking {
        assertEquals(12, database.openHelper.readableDatabase.version)
        val dao = database.noteDao()
        val uuids = dao.getAllNotesSnapshot().map { it.uuid } + dao.getAllFoldersSnapshot().map { it.uuid }
        assertEquals(6, uuids.size)
        assertEquals(uuids.size, uuids.toSet().size)
        uuids.forEach { assertEquals(it, UUID.fromString(it).toString()) }
        // The rest of the rows is untouched.
        assertEquals(listOf("Retained note", "In trash", "Second"), dao.getAllNotesSnapshot().map { it.title })
        assertEquals(5L, dao.getFolderById(3)!!.deletedAt)
    }

    @Test fun validReferencesToExistingObjectsMoveToUuids() = runBlocking {
        val dao = database.noteDao()
        val references = RoomTaskStore(database).snapshot().references.associateBy { it.id }
        fun note(id: Long) = ObjectIdentity(ObjectKinds.NOTE, runBlocking { dao.getNoteById(id)!!.uuid })
        fun folder(id: Long) = ObjectIdentity(ObjectKinds.FOLDER, runBlocking { dao.getFolderById(id)!!.uuid })
        assertEquals(note(1), references.getValue("material").target)
        assertEquals(note(1), references.getValue("description").target)
        assertEquals(note(2), references.getValue("trash-note").target)
        assertEquals(folder(2), references.getValue("folder").target)
        assertEquals(folder(3), references.getValue("trash-folder").target)
        for (id in listOf("material", "description", "trash-note", "folder", "trash-folder"))
            assertFalse(id, references.getValue(id).invalidated)
        // Missing, invalidated or unparsable: the target is left as it was, and the reference is invalidated.
        assertEquals(ObjectIdentity(ObjectKinds.LEGACY_NOTE, "42"), references.getValue("dangling").target)
        assertEquals(ObjectIdentity(ObjectKinds.LEGACY_FOLDER, "42"), references.getValue("dangling-folder").target)
        assertEquals(ObjectIdentity(ObjectKinds.LEGACY_NOTE, "999"), references.getValue("invalidated").target)
        assertEquals(ObjectIdentity(ObjectKinds.LEGACY_NOTE, "3"), references.getValue("invalidated-live-id").target)
        assertEquals(ObjectIdentity(ObjectKinds.LEGACY_NOTE, "three"), references.getValue("not-a-number").target)
        for (id in listOf("dangling", "dangling-folder", "invalidated", "invalidated-live-id", "not-a-number"))
            assertTrue(id, references.getValue(id).invalidated)
        assertEquals(10, references.size)
    }

    @Test fun upgradedReferencesResolveAndLegacyOnesAreMissing() = runBlocking {
        val resolvers = libraryTargetResolvers(database.noteDao())
        val references = RoomTaskStore(database).snapshot().references.associateBy { it.id }
        fun availability(id: String) = runBlocking { resolvers.resolve(references.getValue(id)).availability }
        assertEquals(TargetAvailability.ACTIVE, availability("material"))
        assertEquals(TargetAvailability.ACTIVE, availability("folder"))
        assertEquals(TargetAvailability.IN_TRASH, availability("trash-note"))
        assertEquals(TargetAvailability.IN_TRASH, availability("trash-folder"))
        for (missing in listOf("dangling", "dangling-folder", "invalidated", "invalidated-live-id", "not-a-number"))
            assertEquals(missing, TargetAvailability.MISSING, availability(missing))
        // A legacy identity is missing even when a note with that local ID exists.
        assertEquals(TargetAvailability.MISSING, resolvers.resolve(ObjectIdentity(ObjectKinds.LEGACY_NOTE, "1")).availability)
    }

    @Test fun theUpgradedLibraryExportsAndImportsWithItsLeftoverReferences() = runBlocking {
        // A backup refuses a valid reference to an object it does not contain; the leftovers must not be one.
        val root = Files.createTempDirectory("library-uuid-migration-backup").toFile()
        val restored = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).addCallback(object : RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) { TaskSchema.initialize(db) }
        }).allowMainThreadQueries().build()
        try {
            val bytes = ByteArrayOutputStream().also {
                NoteLibraryBackupService(context, database, NoteContentFileStore(context, File(root, "source"))).exportTo(it)
            }.toByteArray()
            NoteLibraryBackupService(context, restored, NoteContentFileStore(context, File(root, "target")))
                .importFrom(ByteArrayInputStream(bytes))
            val resolvers = libraryTargetResolvers(restored.noteDao())
            val availability = RoomTaskStore(restored).snapshot().references
                .groupingBy { runBlocking { resolvers.resolve(it).availability } }.eachCount()
            assertEquals(mapOf(TargetAvailability.ACTIVE to 3, TargetAvailability.IN_TRASH to 2, TargetAvailability.MISSING to 5), availability)
        } finally {
            restored.close()
            root.deleteRecursively()
        }
    }

    @Test fun newRowsAfterTheUpgradeGetDistinctUuids() = runBlocking {
        val dao = database.noteDao()
        val id = dao.insertNote(NoteEntity(title = "New", folderId = null))
        val existing = dao.getNoteById(1)!!.uuid
        assertNotEquals(existing, dao.getNoteById(id)!!.uuid)
        // The unique index refuses a second row with the same UUID instead of replacing the first.
        val clash = runCatching { dao.insertNote(NoteEntity(title = "Clash", folderId = null, uuid = existing)) }
        assertTrue(clash.isFailure)
        assertEquals("Retained note", dao.getNoteByUuid(existing)!!.title)
    }

    private companion object {
        /** Written by the version 9 app; see TaskPhase3UpgradeDeviceTest. Relative to the module directory. */
        const val FIXTURE = "src/androidTest/assets/databases/ui-phase3-version9.db"
    }
}
