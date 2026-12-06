// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.backup.NoteLibraryBackupService
import com.lavacrafter.notes.data.tasks.RoomTaskStore
import com.lavacrafter.notes.data.tasks.TaskSchema
import com.lavacrafter.notes.data.tasks.libraryTargetResolvers
import com.lavacrafter.notes.data.tasks.upgradeLegacyIdentity
import com.lavacrafter.notes.references.ObjectIdentity
import com.lavacrafter.notes.references.ObjectKinds
import com.lavacrafter.notes.references.TargetAvailability
import com.lavacrafter.notes.tasks.domain.TaskLinkRoles
import com.lavacrafter.notes.tasks.editor.EditorLink
import com.lavacrafter.notes.tasks.editor.FileTaskDraftStore
import com.lavacrafter.notes.tasks.editor.TaskEditValues
import com.lavacrafter.notes.tasks.editor.TaskEditorSession
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/**
 * Room 10 -> 11 on the device's own SQLite: the version 9 fixture written by the version 9 app, with a folder tree,
 * a note in Trash and task references of every kind added, upgraded through the app's migrations. Also a task draft
 * written before the upgrade, and a backup of the upgraded library imported into a new database.
 *
 *   ./gradlew deviceAcceptance -Psuite=com.lavacrafter.notes.data.LibraryUuidUpgradeDeviceTest
 */
@RunWith(AndroidJUnit4::class)
class LibraryUuidUpgradeDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val drafts get() = File(context.noBackupFilesDir, "library-uuid-upgrade-drafts")
    private val files get() = File(context.cacheDir, "library-uuid-upgrade-files")

    @Before fun setUp() { clean() }
    @After fun tearDown() { clean() }

    private fun clean() {
        context.deleteDatabase(NAME)
        drafts.deleteRecursively()
        files.deleteRecursively()
    }

    @Test fun upgradeGivesUuidsAndMovesReferencesDraftsAndBackups(): Unit = runBlocking {
        val file = context.getDatabasePath(NAME).apply { parentFile!!.mkdirs() }
        InstrumentationRegistry.getInstrumentation().context.assets.open("databases/ui-phase3-version9.db").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            assertEquals(9, db.version)
            Log.i(TAG, "sqlite=${db.compileStatement("SELECT sqlite_version()").simpleQueryForString()}")
            // The fixture has folder 1 and note 1, and valid references from tasks link and description-link to note 1.
            db.execSQL("INSERT INTO folders (id, name, parentId, iconName, iconColor) VALUES (2, 'Child', 1, 'folder', '#1976D2')")
            db.execSQL("INSERT INTO folders (id, name, parentId, iconName, iconColor, deletedAt, deletionBatchId) VALUES (3, 'Trashed', NULL, 'folder', '#1976D2', 5, 'batch')")
            db.execSQL("INSERT INTO notes (id, title, folderId, createdAt, deletedAt, previewRevision) VALUES (2, 'In trash', 1, 1, 9, 0)")
            db.execSQL("INSERT INTO notes (id, title, folderId, createdAt, previewRevision) VALUES (3, 'Second', 2, 1, 0)")
            for (row in listOf<Array<Any>>(
                arrayOf("trash-note", "note.v1", "2", 0), arrayOf("folder", "folder.v1", "2", 0),
                arrayOf("dangling", "note.v1", "42", 0), arrayOf("invalidated-live-id", "note.v1", "3", 1),
            )) db.execSQL("INSERT INTO task_references VALUES (?, 'task.v1', 'link', ?, ?, 'material', ?)", row)
        }
        // A draft of a new task from the note's task sidebar, written by the version 10 app.
        val legacyNote = ObjectIdentity(ObjectKinds.LEGACY_NOTE, "1")
        FileTaskDraftStore(drafts).save(TaskEditorSession("sidebar-draft", creationId = "creation", boardId = "board",
            value = TaskEditValues(title = "Unsaved", links = listOf(EditorLink(target = legacyNote, role = TaskLinkRoles.DESCRIPTION))),
            prefillTarget = legacyNote))

        val database = Room.databaseBuilder(context, AppDatabase::class.java, NAME)
            .addMigrations(AppDatabase.MIGRATION_9_10, AppDatabase.MIGRATION_10_11).build()
        try {
            assertEquals(11, database.openHelper.readableDatabase.version)
            val dao = database.noteDao()
            val notes = dao.getAllNotesSnapshot()
            val folders = dao.getAllFoldersSnapshot()
            val uuids = notes.map { it.uuid } + folders.map { it.uuid }
            assertEquals(6, uuids.toSet().size)
            uuids.forEach { assertEquals(it, UUID.fromString(it).toString()) }
            assertEquals(listOf("Retained note", "In trash", "Second"), notes.map { it.title })

            val resolvers = libraryTargetResolvers(dao)
            val references = RoomTaskStore(database).snapshot().references.associateBy { it.id }
            fun note(id: Long) = ObjectIdentity(ObjectKinds.NOTE, notes.single { it.id == id }.uuid)
            assertEquals(note(1), references.getValue("material").target)
            assertEquals(note(1), references.getValue("description").target)
            assertEquals(note(2), references.getValue("trash-note").target)
            assertEquals(ObjectIdentity(ObjectKinds.FOLDER, folders.single { it.id == 2L }.uuid), references.getValue("folder").target)
            assertEquals(ObjectIdentity(ObjectKinds.LEGACY_NOTE, "42"), references.getValue("dangling").target)
            assertEquals(ObjectIdentity(ObjectKinds.LEGACY_NOTE, "999"), references.getValue("invalidated").target)
            assertEquals(ObjectIdentity(ObjectKinds.LEGACY_NOTE, "3"), references.getValue("invalidated-live-id").target)
            val availability = references.mapValues { resolvers.resolve(it.value).availability }
            assertEquals(mapOf(
                "material" to TargetAvailability.ACTIVE, "description" to TargetAvailability.ACTIVE,
                "trash-note" to TargetAvailability.IN_TRASH, "folder" to TargetAvailability.ACTIVE,
                "dangling" to TargetAvailability.MISSING, "invalidated" to TargetAvailability.MISSING,
                "invalidated-live-id" to TargetAvailability.MISSING,
            ), availability)
            Log.i(TAG, "references=$availability")

            val clash = runCatching { dao.insertNote(NoteEntity(title = "Clash", folderId = null, uuid = notes.first().uuid)) }
            assertTrue("a UUID clash aborts instead of replacing", clash.isFailure)
            assertEquals(notes, dao.getAllNotesSnapshot())

            val draft = FileTaskDraftStore(drafts, upgradeIdentity = { dao.upgradeLegacyIdentity(it) })
                .recover(null, "board", note(1))
            assertEquals("sidebar-draft", draft?.sessionId)
            assertEquals(note(1), draft!!.value.links.single().target)

            // A valid reference to a missing object cannot be imported (as before this version); the app never
            // leaves one, since deleting an object invalidates its references.
            RoomTaskStore(database).transaction { state -> state.copy(references = state.references.filterNot { it.id == "dangling" }.toSet()) to Unit }
            val bytes = ByteArrayOutputStream().also {
                NoteLibraryBackupService(context, database, NoteContentFileStore(context, File(files, "source"))).exportTo(it)
            }.toByteArray()
            val restored = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) { TaskSchema.initialize(db) }
            }).build()
            try {
                NoteLibraryBackupService(context, restored, NoteContentFileStore(context, File(files, "target")))
                    .importFrom(ByteArrayInputStream(bytes))
                assertEquals(uuids.toSet(), (restored.noteDao().getAllNotesSnapshot().map { it.uuid } +
                    restored.noteDao().getAllFoldersSnapshot().map { it.uuid }).toSet())
                val restoredResolvers = libraryTargetResolvers(restored.noteDao())
                val restoredReferences = RoomTaskStore(restored).snapshot().references
                assertEquals(references.size - 1, restoredReferences.size)
                assertEquals((availability - "dangling").values.sorted(), restoredReferences.map { restoredResolvers.resolve(it).availability }.sorted())
            } finally { restored.close() }
        } finally { database.close() }
        Log.i(TAG, "LIBRARY_UUID_UPGRADE_OK")
    }

    private companion object {
        const val NAME = "library-uuid-upgrade.db"
        const val TAG = "LibraryUuidUpgrade"
    }
}
