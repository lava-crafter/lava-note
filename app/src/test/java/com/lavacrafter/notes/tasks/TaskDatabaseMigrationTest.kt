// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.backup.NoteLibraryBackupService
import com.lavacrafter.notes.data.tasks.*
import com.lavacrafter.notes.tasks.domain.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Host counterpart of the instrumented fixture: validates the actual Room upgrades offline. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TaskDatabaseMigrationTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val name = "lava_note_database"
    @Before fun before() { AppDatabase.closeAndClearForTesting(); context.deleteDatabase(name) }
    @After fun after() { AppDatabase.closeAndClearForTesting(); context.deleteDatabase(name) }

    @Test fun versionEightUpgradePreservesLibraryAndSeedsExactlyOnce() = runBlocking {
        fixture(8)
        var db = AppDatabase.getDatabase(context)
        val initial = RoomTaskStore(db).snapshot() // Forces upgrade and Room schema validation.
        assertEquals(TaskDefaults.snapshot(), initial)
        assertEquals("Folder", db.noteDao().getFolderById(1)?.name)
        assertNull(db.noteDao().getFolderById(1)?.deletedAt)
        val active = requireNotNull(db.noteDao().getNoteById(1))
        assertEquals("Active", active.title)
        assertEquals(1L, active.folderId)
        assertEquals("active.png", active.previewPath)
        assertEquals(2L, active.previewRevision)
        val trash = requireNotNull(db.noteDao().getNoteById(2))
        assertEquals(3L, trash.deletedAt)
        assertEquals(1L, trash.folderId)
        assertEquals("trash.png", trash.previewPath)
        assertNull(trash.deletionBatchId)
        db.openHelper.readableDatabase.query("SELECT snapshotBlob FROM workspaces WHERE workspaceId='w'").use {
            assertTrue(it.moveToFirst()); assertArrayEquals(byteArrayOf(1, 2, 3), it.getBlob(0))
        }
        db.openHelper.readableDatabase.query("SELECT stateBlob FROM note_last_sessions WHERE noteId=1").use {
            assertTrue(it.moveToFirst()); assertArrayEquals(byteArrayOf(4, 5), it.getBlob(0))
        }
        val repository = TaskRepository(RoomTaskStore(db), targets = libraryTargetResolvers(db.noteDao()))
        repository.renameBoard("global", "My board")
        (0..7).forEach { repository.deleteTag("category-$it") }
        val expected = repository.snapshot()
        AppDatabase.closeAndClearForTesting()
        db = AppDatabase.getDatabase(context)
        assertEquals(expected, RoomTaskStore(db).snapshot())
        assertTrue(RoomTaskStore(db).snapshot().tags.values.none { it.groupId == "category" })
    }

    @Test fun newDatabaseUsesTheSameInitializationAsUpgradedDatabase() = runBlocking {
        assertEquals(TaskDefaults.snapshot(), RoomTaskStore(AppDatabase.getDatabase(context)).snapshot())
    }

    @Test fun missingMigrationRejectsDatabaseWithoutErasingData() {
        fixture(AppDatabase.VERSION)
        val failure = runCatching { AppDatabase.getDatabase(context).openHelper.writableDatabase }.exceptionOrNull()
        assertNotNull(failure)
        AppDatabase.closeAndClearForTesting()
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            assertEquals(AppDatabase.VERSION, db.version)
            db.rawQuery("SELECT title FROM notes WHERE id=1", null).use {
                assertTrue(it.moveToFirst()); assertEquals("Active", it.getString(0))
            }
        }
    }

    @Test fun versionElevenUpgradeKeepsTasksFollowingTheSettingWithoutReminders() = runBlocking {
        fixture(8)
        upgradeOutsideRoom(11) { db ->
            db.execSQL("INSERT INTO tasks (id, title, createdAtUtcMillis, updatedAtUtcMillis, description, descriptionFormat, " +
                "materials, materialsFormat, dueAtUtcMillis, dueDateOnly, deletedAtUtcMillis, hasCompletionHistory, " +
                "previousStatusTagId, materialsEnabled) VALUES ('t', 'Due', 1, 2, '', 'MARKDOWN', '', 'PLAIN', 500, 0, NULL, 0, NULL, 0)")
            db.execSQL("INSERT INTO task_board_memberships (boardId, taskId) VALUES ('global', 't')")
        }

        val db = AppDatabase.getDatabase(context)
        val store = RoomTaskStore(db)
        val task = store.snapshot().tasks.getValue("t") // Forces the upgrade and Room schema validation.
        assertEquals(500L, task.dueAtUtcMillis)
        assertNull(task.dueReminderLeadMinutes)
        assertTrue(store.snapshot().reminders.isEmpty())
        store.transaction { it.copy(tasks = it.tasks + ("t" to task.copy(dueReminderLeadMinutes = 60)),
            reminders = mapOf("r" to TaskReminder("r", "t", 400, "Soon"))) to Unit }
        AppDatabase.closeAndClearForTesting()
        val reopened = RoomTaskStore(AppDatabase.getDatabase(context)).snapshot()
        assertEquals(60, reopened.tasks.getValue("t").dueReminderLeadMinutes)
        assertEquals(mapOf("r" to TaskReminder("r", "t", 400, "Soon")), reopened.reminders)
    }

    @Test fun versionThirteenUpgradeKeepsTheOrderTagsAndGroupsWereShownIn() = runBlocking {
        fixture(8)
        fun ids(db: SupportSQLiteDatabase, table: String) = db.query("SELECT * FROM $table").use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
        lateinit var groups: List<String>
        lateinit var tags: List<String>
        upgradeOutsideRoom(13) { db ->
            db.execSQL("DELETE FROM task_tags WHERE id = 'category-2'")
            db.execSQL("INSERT INTO task_tag_groups VALUES ('a-group', 'Course', 'course', 'SINGLE')")
            db.execSQL("INSERT INTO task_tags VALUES ('zz', 'category', 'Late', 'late', 1, NULL), ('a-tag', 'status', 'Later', 'later', 1, NULL)")
            groups = ids(db, "task_tag_groups")
            tags = ids(db, "task_tags")
        }
        assertEquals(listOf("status", "category", "a-group"), groups)
        assertEquals(listOf("zz", "a-tag"), tags.takeLast(2))

        val upgraded = RoomTaskStore(AppDatabase.getDatabase(context)).snapshot()
        assertEquals(groups, upgraded.groups.keys.toList())
        assertEquals(tags, upgraded.tags.keys.toList())
        assertEquals(tags.indices.map { it.toLong() }, upgraded.tags.values.map { it.position })
    }

    /** A restore replaces the starting tags, which it recognises by comparing them with those of a new installation. */
    @Test fun anUpgradedLibraryNobodyChangedTakesOverTheConfigurationOfABackup() = runBlocking {
        fixture(8)
        upgradeOutsideRoom(13) { db -> listOf("notes", "folders", "workspaces").forEach { db.execSQL("DELETE FROM $it") } }
        val db = AppDatabase.getDatabase(context)
        val files = java.nio.file.Files.createTempDirectory("upgraded-library").toFile()
        try {
            val service = NoteLibraryBackupService(context, db, NoteContentFileStore(context, files))
            val bytes = java.io.ByteArrayOutputStream().also { service.exportTo(it) }.toByteArray()
            service.importFrom(java.io.ByteArrayInputStream(bytes))
        } finally { files.deleteRecursively() }
        val restored = RoomTaskStore(db).snapshot()
        assertFalse("status" in restored.groups)
        assertEquals(TaskDefaults.snapshot().tags.values.map { it.name to it.position }, restored.tags.values.map { it.name to it.position })
    }

    @Test fun migrationFailureRollsBackEarlierDdlAndKeepsVersionEightLibrary() {
        fixture(8)
        val path = context.getDatabasePath(name).path
        SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READWRITE).use {
            // Force failure after ALTER TABLE and the first task tables have already executed.
            it.execSQL("CREATE TABLE task_tags (legacy TEXT)")
        }
        assertTrue(runCatching { AppDatabase.getDatabase(context).openHelper.writableDatabase }.isFailure)
        AppDatabase.closeAndClearForTesting()
        SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            assertEquals(8, db.version)
            db.rawQuery("PRAGMA table_info(folders)", null).use { cursor ->
                val names = mutableListOf<String>()
                while (cursor.moveToNext()) names += cursor.getString(1)
                assertFalse("deletedAt" in names)
                assertFalse("deletionBatchId" in names)
            }
            db.rawQuery("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='tasks'", null).use {
                assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0))
            }
            db.rawQuery("SELECT title FROM notes WHERE id=2", null).use {
                assertTrue(it.moveToFirst()); assertEquals("Trash", it.getString(0))
            }
        }
    }

    /** Brings the version 8 fixture to [version] with the real migrations and lets [change] add rows as that version stored them. */
    private fun upgradeOutsideRoom(version: Int, change: (SupportSQLiteDatabase) -> Unit) {
        val helper = FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(context).name(name)
            .callback(object : SupportSQLiteOpenHelper.Callback(version) {
                override fun onCreate(db: SupportSQLiteDatabase) = Unit
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                    AppDatabase.MIGRATIONS.filter { it.startVersion in oldVersion until newVersion }.forEach { it.migrate(db) }
            }).build())
        change(helper.writableDatabase)
        helper.close()
    }

    private fun fixture(version: Int) {
        val file = context.getDatabasePath(name); file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE folders (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, parentId INTEGER, iconName TEXT NOT NULL, iconColor TEXT NOT NULL)")
            db.execSQL("CREATE TABLE notes (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL, folderId INTEGER, createdAt INTEGER NOT NULL, deletedAt INTEGER, previewPath TEXT, previewRevision INTEGER NOT NULL DEFAULT 0, canvasWidth REAL, canvasHeight REAL, canvasPageHeight REAL, FOREIGN KEY(folderId) REFERENCES folders(id) ON UPDATE NO ACTION ON DELETE SET NULL)")
            db.execSQL("CREATE INDEX index_notes_folderId ON notes(folderId)")
            db.execSQL("CREATE TABLE workspaces (workspaceId TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, isPinned INTEGER NOT NULL, createdAtUtcMillis INTEGER NOT NULL, updatedAtUtcMillis INTEGER NOT NULL, lastActivatedAtUtcMillis INTEGER NOT NULL, orderKey INTEGER NOT NULL, snapshotBlob BLOB NOT NULL, foregroundDirty INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE TABLE note_last_sessions (noteId INTEGER NOT NULL PRIMARY KEY, updatedAtUtcMillis INTEGER NOT NULL, stateBlob BLOB NOT NULL)")
            db.execSQL("INSERT INTO folders VALUES(1,'Folder',NULL,'folder','#1976D2')")
            db.execSQL("INSERT INTO notes(id,title,folderId,createdAt,deletedAt,previewPath,previewRevision) VALUES(1,'Active',1,1,NULL,'active.png',2),(2,'Trash',1,2,3,'trash.png',4)")
            db.execSQL("INSERT INTO workspaces VALUES('w','Workspace',0,1,2,3,4,?,0)", arrayOf(byteArrayOf(1, 2, 3)))
            db.execSQL("INSERT INTO note_last_sessions VALUES(1,5,?)", arrayOf(byteArrayOf(4, 5)))
            db.version = version
        }
    }
}
