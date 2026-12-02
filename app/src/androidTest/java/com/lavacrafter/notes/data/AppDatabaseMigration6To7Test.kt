// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppDatabaseMigration6To7Test {
    @Before
    fun resetDatabaseBeforeFixture() {
        AppDatabase.closeAndClearForTesting()
    }

    @After
    fun resetDatabaseAfterTest() {
        AppDatabase.closeAndClearForTesting()
    }

    @Test
    fun migrationTruncatesNamesAndMovesNotesOutOfDeletedDeepFolders() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.deleteDatabase(DATABASE_NAME)
        val path = context.getDatabasePath(DATABASE_NAME)
        path.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(path, null).use { db ->
            createVersionSixSchema(db)
            var parentId: Long? = null
            repeat(11) { index ->
                db.execSQL(
                    "INSERT INTO folders(id, name, parentId, iconName, iconColor) VALUES(?, ?, ?, 'folder', '#1976D2')",
                    arrayOf<Any?>(index + 1L, if (index == 0) "  ${"😀".repeat(35)}  " else "Level ${index + 1}", parentId),
                )
                parentId = index + 1L
            }
            db.execSQL(
                "INSERT INTO notes(id, title, folderId, createdAt, deletedAt, previewPath, canvasWidth, canvasHeight, canvasPageHeight) " +
                    "VALUES(1, 'Deep note', 11, 1, NULL, NULL, NULL, NULL, NULL)"
            )
            db.version = 6
        }

        val database = AppDatabase.getDatabase(context)
        val folders = kotlinx.coroutines.runBlocking { database.noteDao().getAllFoldersSnapshot() }
        val note = kotlinx.coroutines.runBlocking { database.noteDao().getNoteById(1L) }

        assertEquals(10, folders.size)
        assertEquals(30, folders.first { it.id == 1L }.name.codePointCount(0, folders.first { it.id == 1L }.name.length))
        assertEquals(10L, requireNotNull(note).folderId)
    }

    private fun createVersionSixSchema(db: SQLiteDatabase) {
        db.execSQL("PRAGMA foreign_keys=ON")
        db.execSQL("CREATE TABLE folders (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, parentId INTEGER, iconName TEXT NOT NULL, iconColor TEXT NOT NULL)")
        db.execSQL("CREATE TABLE notes (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL, folderId INTEGER, createdAt INTEGER NOT NULL, deletedAt INTEGER, previewPath TEXT, canvasWidth REAL, canvasHeight REAL, canvasPageHeight REAL, FOREIGN KEY(folderId) REFERENCES folders(id) ON UPDATE NO ACTION ON DELETE SET NULL)")
        db.execSQL("CREATE INDEX index_notes_folderId ON notes(folderId)")
        db.execSQL("CREATE TABLE workspaces (workspaceId TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, isPinned INTEGER NOT NULL, createdAtUtcMillis INTEGER NOT NULL, updatedAtUtcMillis INTEGER NOT NULL, lastActivatedAtUtcMillis INTEGER NOT NULL, orderKey INTEGER NOT NULL, snapshotBlob BLOB NOT NULL, foregroundDirty INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE note_last_sessions (noteId INTEGER NOT NULL PRIMARY KEY, updatedAtUtcMillis INTEGER NOT NULL, stateBlob BLOB NOT NULL)")
    }

    private companion object {
        const val DATABASE_NAME = "lava_note_database"
    }
}
