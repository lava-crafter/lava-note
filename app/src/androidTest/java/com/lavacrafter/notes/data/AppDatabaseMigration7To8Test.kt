// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppDatabaseMigration7To8Test {
    @Before
    fun resetDatabaseBeforeFixture() {
        AppDatabase.closeAndClearForTesting()
    }

    @After
    fun resetDatabaseAfterTest() {
        AppDatabase.closeAndClearForTesting()
    }

    @Test
    fun migrationInvalidatesLegacyPreviewAndInitializesRevision() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.deleteDatabase(DATABASE_NAME)
        val path = context.getDatabasePath(DATABASE_NAME)
        path.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(path, null).use { db ->
            createVersionSevenSchema(db)
            db.execSQL(
                "INSERT INTO notes(id, title, folderId, createdAt, deletedAt, previewPath, canvasWidth, canvasHeight, canvasPageHeight) " +
                    "VALUES(1, 'Preview note', NULL, 1, NULL, '/notes/1/preview.png', NULL, NULL, NULL)",
            )
            db.version = 7
        }

        val note = runBlocking { AppDatabase.getDatabase(context).noteDao().getNoteById(1L) }

        assertNull(requireNotNull(note).previewPath)
        assertEquals(0L, note.previewRevision)
    }

    private fun createVersionSevenSchema(db: SQLiteDatabase) {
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
