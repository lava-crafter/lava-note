// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Room 12 -> 13: sync marks and modification times, on a database that starts as the version 9 app wrote it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SyncMarkMigrationTest {
    private val context = RuntimeEnvironment.getApplication()
    private val name = "sync-mark-migration.db"

    @Before fun setUp() {
        context.deleteDatabase(name)
        File(FIXTURE).copyTo(context.getDatabasePath(name).apply { parentFile!!.mkdirs() })
    }

    @After fun tearDown() { context.deleteDatabase(name) }

    private fun open() = Room.databaseBuilder(context, AppDatabase::class.java, name)
        .addMigrations(*AppDatabase.MIGRATIONS).allowMainThreadQueries().build()

    @Test fun aVersion9DatabaseUpgradesToTheCurrentVersion() = runBlocking {
        val db = open()
        try {
            assertEquals(AppDatabase.VERSION, db.openHelper.readableDatabase.version)
            assertEquals(listOf("Retained folder"), db.noteDao().getAllFoldersSnapshot().map { it.name })
            assertEquals(listOf("Retained note"), db.noteDao().getAllNotesSnapshot().map { it.title })
            assertNothingIsSet(db)
        } finally { db.close() }
    }

    @Test fun aVersion12DatabaseKeepsItsRowsWithoutMarksOrTimes() = runBlocking {
        // Bring the fixture to version 12 outside Room, with rows as that version stored them.
        val helper = FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(context).name(name)
            .callback(object : SupportSQLiteOpenHelper.Callback(12) {
                override fun onCreate(db: SupportSQLiteDatabase) = Unit
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                    AppDatabase.MIGRATIONS.filter { it.startVersion in oldVersion until newVersion }.forEach { it.migrate(db) }
            }).build())
        helper.writableDatabase.run {
            execSQL("INSERT INTO folders (id, name, parentId, iconName, iconColor, deletedAt, deletionBatchId, uuid) " +
                "VALUES (2, 'Trashed', 1, 'work', '#D32F2F', 5, 'batch', 'folder-uuid')")
            execSQL("INSERT INTO notes (id, title, folderId, createdAt, deletedAt, previewPath, previewRevision, canvasWidth, " +
                "canvasHeight, canvasPageHeight, deletionBatchId, uuid) VALUES (2, 'Second', 2, 3, 5, 'p.png', 4, 1.0, 2.0, 3.0, 'batch', 'note-uuid')")
        }
        helper.close()
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { assertEquals(12, it.version) }

        val folder = FolderEntity(2, "Trashed", 1, "work", "#D32F2F", 5, "batch", "folder-uuid")
        val note = NoteEntity(2, "Second", 2, 3, 5, "p.png", 4, 1f, 2f, 3f, "batch", "note-uuid")
        // Room checks the upgraded schema when it opens the database, and once more on the way back.
        repeat(2) {
            val db = open()
            try {
                assertEquals(AppDatabase.VERSION, db.openHelper.readableDatabase.version)
                assertEquals(folder, db.noteDao().getFolderById(2))
                assertEquals(note, db.noteDao().getNoteById(2))
                assertNothingIsSet(db)
            } finally { db.close() }
        }
    }

    private suspend fun assertNothingIsSet(db: AppDatabase) {
        val folders = db.noteDao().getAllFoldersSnapshot()
        assertEquals(folders.map { it.copy(syncMark = SyncMark.FOLLOW, syncMarkChangedAt = null, modifiedAt = null) }, folders)
        val notes = db.noteDao().getAllNotesSnapshot()
        assertEquals(notes.map { it.copy(modifiedAt = null) }, notes)
        assertNull(db.noteDao().getLibrarySettings())
    }

    private companion object {
        /** Written by the version 9 app; see TaskPhase3UpgradeDeviceTest. Relative to the module directory. */
        const val FIXTURE = "src/androidTest/assets/databases/ui-phase3-version9.db"
    }
}
