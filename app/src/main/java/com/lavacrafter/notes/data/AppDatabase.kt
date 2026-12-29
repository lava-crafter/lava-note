// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.lavacrafter.notes.data.tasks.*
import com.lavacrafter.notes.references.ObjectKinds

@Database(
    entities = [FolderEntity::class, NoteEntity::class, WorkspaceEntity::class, NoteLastSessionEntity::class,
        TaskEntity::class, TaskTagGroupEntity::class, TaskTagEntity::class, TaskBoardEntity::class,
        TaskBoardConfigurationEntity::class, TaskTagColumnEntity::class, TaskTagAssignmentEntity::class,
        TaskBoardMembershipEntity::class, TaskOrderEntity::class, TaskRoleEntity::class, TaskReferenceEntity::class,
        TaskReminderEntity::class, LibrarySettingsEntity::class],
    version = AppDatabase.VERSION,
    exportSchema = false,
)
@TypeConverters(SyncMarkConverter::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun noteDao(): NoteDao
    abstract fun workspaceDao(): WorkspaceDao
    internal abstract fun taskDao(): TaskDao

    /** The only writer of the note library tables; see [LibraryStore]. */
    val libraryStore: LibraryStore by lazy { LibraryStore(this) }

    companion object {
        /** The schema version; tests derive "newer than this app" from it. */
        internal const val VERSION = 14

        @Volatile
        private var INSTANCE: AppDatabase? = null
        
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notes ADD COLUMN canvasWidth REAL")
                db.execSQL("ALTER TABLE notes ADD COLUMN canvasHeight REAL")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notes ADD COLUMN canvasPageHeight REAL")
                db.execSQL("UPDATE notes SET canvasPageHeight = canvasHeight WHERE canvasPageHeight IS NULL")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE folders ADD COLUMN iconName TEXT NOT NULL DEFAULT 'folder'")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE folders ADD COLUMN iconColor TEXT NOT NULL DEFAULT '#1976D2'")
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS workspaces (
                        workspaceId TEXT NOT NULL PRIMARY KEY,
                        name TEXT NOT NULL,
                        isPinned INTEGER NOT NULL,
                        createdAtUtcMillis INTEGER NOT NULL,
                        updatedAtUtcMillis INTEGER NOT NULL,
                        lastActivatedAtUtcMillis INTEGER NOT NULL,
                        orderKey INTEGER NOT NULL,
                        snapshotBlob BLOB NOT NULL,
                        foregroundDirty INTEGER NOT NULL DEFAULT 0
                    )""".trimIndent()
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS note_last_sessions (
                        noteId INTEGER NOT NULL PRIMARY KEY,
                        updatedAtUtcMillis INTEGER NOT NULL,
                        stateBlob BLOB NOT NULL
                    )""".trimIndent()
                )
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("UPDATE folders SET name = substr(trim(name), 1, 30)")
                db.execSQL(
                    """WITH RECURSIVE tree(id, parentId, depth, ancestor10) AS (
                        SELECT id, parentId, 1, id FROM folders WHERE parentId IS NULL
                        UNION ALL
                        SELECT f.id, f.parentId, tree.depth + 1,
                               CASE WHEN tree.depth = 9 THEN f.id ELSE tree.ancestor10 END
                        FROM folders f JOIN tree ON f.parentId = tree.id
                    )
                    UPDATE notes SET folderId = (
                        SELECT ancestor10 FROM tree WHERE tree.id = notes.folderId
                    ) WHERE folderId IN (SELECT id FROM tree WHERE depth > 10)""".trimIndent()
                )
                db.execSQL(
                    """WITH RECURSIVE tree(id, parentId, depth) AS (
                        SELECT id, parentId, 1 FROM folders WHERE parentId IS NULL
                        UNION ALL SELECT f.id, f.parentId, tree.depth + 1
                        FROM folders f JOIN tree ON f.parentId = tree.id
                    ) DELETE FROM folders WHERE id IN (SELECT id FROM tree WHERE depth > 10)""".trimIndent()
                )
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notes ADD COLUMN previewRevision INTEGER NOT NULL DEFAULT 0")
                // Version 7 previews were generated from the whole note and do not
                // satisfy the version 8 first-page-only preview contract.
                db.execSQL("UPDATE notes SET previewPath = NULL")
            }
        }

        internal val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE folders ADD COLUMN deletedAt INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE folders ADD COLUMN deletionBatchId TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE notes ADD COLUMN deletionBatchId TEXT DEFAULT NULL")
                TaskSchema.create(db)
                TaskSchema.initializeVersion9(db)
            }
        }

        internal val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tasks ADD COLUMN materialsEnabled INTEGER NOT NULL DEFAULT 0")
                db.execSQL("""UPDATE tasks SET materialsEnabled = CASE WHEN materials <> '' OR EXISTS (
                    SELECT 1 FROM task_references WHERE sourceKind = 'task.v1' AND sourceId = tasks.id AND role = 'material'
                ) THEN 1 ELSE 0 END""".trimIndent())
                db.execSQL("UPDATE tasks SET descriptionFormat = 'MARKDOWN'")
            }
        }

        /**
         * Gives every note and folder a UUID and moves task references from local Room IDs (`note.v1`,
         * `folder.v1`) to UUIDs (`note.v2`, `folder.v2`). A reference is rewritten only while it is valid and its
         * object still exists; the rest keep their legacy kind and resolve as missing, as they did before. A valid
         * one left over names nothing any more, so it is invalidated: a backup refuses a valid reference to an object
         * it does not contain.
         *
         * The kinds are written out rather than taken from [ObjectKinds], whose values may change after this version.
         */
        internal val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val noteUuids = addUuidColumn(db, "notes")
                val folderUuids = addUuidColumn(db, "folders")
                val legacy = mapOf(
                    "note.v1" to ("note.v2" to noteUuids),
                    "folder.v1" to ("folder.v2" to folderUuids),
                )
                val rewrites = mutableListOf<Array<Any>>()
                db.query(
                    "SELECT id, targetKind, targetId FROM task_references " +
                        "WHERE invalidated = 0 AND targetKind IN ('note.v1', 'folder.v1')",
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val (kind, uuids) = legacy.getValue(cursor.getString(1))
                        // The same parsing the legacy resolvers used.
                        val uuid = cursor.getString(2).toLongOrNull()?.let(uuids::get) ?: continue
                        rewrites += arrayOf(kind, uuid, cursor.getString(0))
                    }
                }
                rewrites.forEach { db.execSQL("UPDATE task_references SET targetKind = ?, targetId = ? WHERE id = ?", it) }
                db.execSQL("UPDATE task_references SET invalidated = 1 WHERE invalidated = 0 AND targetKind IN ('note.v1', 'folder.v1')")
            }

            /** Adds the column, fills it row by row (SQLite has no UUID function) and returns the IDs given. */
            private fun addUuidColumn(db: SupportSQLiteDatabase, table: String): Map<Long, String> {
                // SQLite needs a default to add a NOT NULL column; every row is filled before the unique index exists.
                db.execSQL("ALTER TABLE $table ADD COLUMN uuid TEXT NOT NULL DEFAULT ''")
                val ids = buildList { db.query("SELECT id FROM $table").use { while (it.moveToNext()) add(it.getLong(0)) } }
                val uuids = ids.associateWith { newLibraryUuid() }
                uuids.forEach { (id, uuid) -> db.execSQL("UPDATE $table SET uuid = ? WHERE id = ?", arrayOf<Any>(uuid, id)) }
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_${table}_uuid ON $table (uuid)")
                return uuids
            }
        }

        /**
         * Adds task reminders: a per-task due reminder lead (NULL follows the app setting) and the
         * reminders the user sets on a task. Existing tasks keep following the app setting and have none.
         */
        internal val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tasks ADD COLUMN dueReminderLeadMinutes INTEGER")
                db.execSQL("CREATE TABLE IF NOT EXISTS task_reminders (id TEXT NOT NULL, taskId TEXT NOT NULL, " +
                    "atUtcMillis INTEGER NOT NULL, message TEXT NOT NULL, PRIMARY KEY(id))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_task_reminders_taskId ON task_reminders (taskId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_task_reminders_atUtcMillis ON task_reminders (atUtcMillis)")
            }
        }

        /**
         * Adds the sync marks of folders and of the library root, and the modification times of folders and
         * notes. Existing folders follow the root, which has no settings row and so does not sync. When
         * existing rows were last changed is not known, so their times stay empty.
         */
        internal val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE folders ADD COLUMN syncMark INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE folders ADD COLUMN syncMarkChangedAt INTEGER")
                db.execSQL("ALTER TABLE folders ADD COLUMN modifiedAt INTEGER")
                db.execSQL("ALTER TABLE notes ADD COLUMN modifiedAt INTEGER")
                db.execSQL("CREATE TABLE IF NOT EXISTS library_settings (id INTEGER NOT NULL, " +
                    "rootSyncMark INTEGER NOT NULL, rootSyncMarkChangedAt INTEGER, PRIMARY KEY(id))")
            }
        }

        /** Gives task tags and their groups a position, in the order they were shown in until now. */
        internal val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE task_tag_groups ADD COLUMN position INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE task_tags ADD COLUMN position INTEGER NOT NULL DEFAULT 0")
                TaskSchema.numberLabels(db)
            }
        }

        /** Every migration, in order; the app and the upgrade tests open older databases with this list. */
        internal val MIGRATIONS: Array<Migration> = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
            MIGRATION_9_10,
            MIGRATION_10_11,
            MIGRATION_11_12,
            MIGRATION_12_13,
            MIGRATION_13_14,
        )

        @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
        fun closeAndClearForTesting() {
            synchronized(this) {
                INSTANCE?.close()
                INSTANCE = null
            }
        }

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "lava_note_database"
                )
                .addMigrations(*MIGRATIONS)
                .addCallback(object : Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        TaskSchema.initialize(db)
                    }
                })
                .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
