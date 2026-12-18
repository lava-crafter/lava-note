// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppDatabaseMigration8To9Test {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before fun reset() { AppDatabase.closeAndClearForTesting(); context.deleteDatabase(NAME) }
    @After fun close() { AppDatabase.closeAndClearForTesting(); context.deleteDatabase(NAME) }

    @Test fun migrationPreservesExistingRowsAndSeedsTaskDefaults() = runBlocking {
        createFixture(8)
        val db = AppDatabase.getDatabase(context)
        db.openHelper.readableDatabase.query("SELECT name FROM folders WHERE id=1").use {
            assertTrue(it.moveToFirst()); assertEquals("Folder", it.getString(0))
        }
        assertEquals("Active", db.noteDao().getNoteById(1L)?.title)
        assertEquals("Trash", db.noteDao().getNoteById(2L)?.title)
        assertEquals(3L, db.noteDao().getNoteById(2L)?.deletedAt)
        assertEquals(1L, db.noteDao().getNoteById(2L)?.folderId)
        assertEquals("active.png", db.noteDao().getNoteById(1L)?.previewPath)
        assertEquals(2L, db.noteDao().getNoteById(1L)?.previewRevision)
        db.openHelper.readableDatabase.query("SELECT snapshotBlob FROM workspaces WHERE workspaceId='w'").use {
            assertTrue(it.moveToFirst()); assertArrayEquals(byteArrayOf(1, 2, 3), it.getBlob(0))
        }
        db.openHelper.readableDatabase.query("SELECT stateBlob FROM note_last_sessions WHERE noteId=1").use {
            assertTrue(it.moveToFirst()); assertArrayEquals(byteArrayOf(4, 5), it.getBlob(0))
        }
        db.openHelper.readableDatabase.query("SELECT deletedAt, deletionBatchId FROM folders WHERE id=1").use {
            assertTrue(it.moveToFirst()); assertTrue(it.isNull(0)); assertTrue(it.isNull(1))
        }
        db.openHelper.readableDatabase.query("SELECT deletionBatchId FROM notes WHERE id=2").use {
            assertTrue(it.moveToFirst()); assertTrue(it.isNull(0))
        }
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM task_roles").use {
            assertTrue(it.moveToFirst()); assertEquals(1, it.getInt(0))
        }
        val store = com.lavacrafter.notes.data.tasks.RoomTaskStore(db)
        assertEquals(com.lavacrafter.notes.tasks.domain.TaskDefaults.snapshot(), store.snapshot())
        val repository = com.lavacrafter.notes.tasks.domain.TaskRepository(store,
            targets = com.lavacrafter.notes.data.tasks.libraryTargetResolvers(db.noteDao()))
        (0..7).forEach { repository.deleteTag("category-$it") }
        repository.renameBoard("global", "Renamed")
        AppDatabase.closeAndClearForTesting()
        val reopened = AppDatabase.getDatabase(context)
        reopened.openHelper.readableDatabase.query("SELECT COUNT(*) FROM task_roles").use {
            assertTrue(it.moveToFirst()); assertEquals(1, it.getInt(0))
        }
        reopened.openHelper.readableDatabase.query("SELECT COUNT(*) FROM task_tag_groups").use {
            assertTrue(it.moveToFirst()); assertEquals(2, it.getInt(0))
        }
        val snapshot = com.lavacrafter.notes.data.tasks.RoomTaskStore(reopened).snapshot()
        assertTrue(snapshot.tags.values.none { it.groupId == "category" })
        assertEquals("Renamed", snapshot.boards.getValue("global").name)
    }

    @Test fun newerDatabaseFailsDowngradeWithoutDeletingFixture() {
        createFixture(AppDatabase.VERSION + 1)
        try {
            AppDatabase.getDatabase(context).openHelper.writableDatabase
            fail("Expected downgrade to be rejected")
        } catch (_: IllegalStateException) { }
        SQLiteDatabase.openDatabase(context.getDatabasePath(NAME).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT title FROM notes WHERE id=1", null).use {
                assertTrue(it.moveToFirst()); assertEquals("Active", it.getString(0))
            }
        }
    }

    private fun createFixture(version: Int) {
        val file = context.getDatabasePath(NAME); file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("PRAGMA foreign_keys=ON")
            db.execSQL("CREATE TABLE folders (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, parentId INTEGER, iconName TEXT NOT NULL, iconColor TEXT NOT NULL)")
            db.execSQL("CREATE TABLE notes (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL, folderId INTEGER, createdAt INTEGER NOT NULL, deletedAt INTEGER, previewPath TEXT, previewRevision INTEGER NOT NULL DEFAULT 0, canvasWidth REAL, canvasHeight REAL, canvasPageHeight REAL, FOREIGN KEY(folderId) REFERENCES folders(id) ON UPDATE NO ACTION ON DELETE SET NULL)")
            db.execSQL("CREATE INDEX index_notes_folderId ON notes(folderId)")
            db.execSQL("CREATE TABLE workspaces (workspaceId TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, isPinned INTEGER NOT NULL, createdAtUtcMillis INTEGER NOT NULL, updatedAtUtcMillis INTEGER NOT NULL, lastActivatedAtUtcMillis INTEGER NOT NULL, orderKey INTEGER NOT NULL, snapshotBlob BLOB NOT NULL, foregroundDirty INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE TABLE note_last_sessions (noteId INTEGER NOT NULL PRIMARY KEY, updatedAtUtcMillis INTEGER NOT NULL, stateBlob BLOB NOT NULL)")
            if (version >= 9) {
                db.execSQL("ALTER TABLE folders ADD COLUMN deletedAt INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE folders ADD COLUMN deletionBatchId TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE notes ADD COLUMN deletionBatchId TEXT DEFAULT NULL")
            }
            db.execSQL("INSERT INTO folders(id,name,parentId,iconName,iconColor) VALUES(1,'Folder',NULL,'folder','#1976D2')")
            db.execSQL("INSERT INTO notes(id,title,folderId,createdAt,deletedAt,previewPath,previewRevision) VALUES(1,'Active',1,1,NULL,'active.png',2),(2,'Trash',1,2,3,'trash.png',4)")
            db.execSQL("INSERT INTO workspaces VALUES('w','Workspace',0,1,2,3,4,?,0)", arrayOf(byteArrayOf(1, 2, 3)))
            db.execSQL("INSERT INTO note_last_sessions VALUES(1,5,?)", arrayOf(byteArrayOf(4, 5)))
            db.version = version
        }
    }

    private companion object { const val NAME = "lava_note_database" }
}
