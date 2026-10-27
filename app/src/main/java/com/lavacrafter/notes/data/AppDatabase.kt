package com.lavacrafter.notes.data
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/


import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.lavacrafter.notes.data.tasks.*

@Database(
    entities = [FolderEntity::class, NoteEntity::class, WorkspaceEntity::class, NoteLastSessionEntity::class,
        TaskEntity::class, TaskTagGroupEntity::class, TaskTagEntity::class, TaskBoardEntity::class,
        TaskBoardConfigurationEntity::class, TaskTagColumnEntity::class, TaskTagAssignmentEntity::class,
        TaskBoardMembershipEntity::class, TaskOrderEntity::class, TaskRoleEntity::class, TaskReferenceEntity::class],
    version = 10,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun noteDao(): NoteDao
    abstract fun workspaceDao(): WorkspaceDao
    internal abstract fun taskDao(): TaskDao

    companion object {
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

        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE folders ADD COLUMN deletedAt INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE folders ADD COLUMN deletionBatchId TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE notes ADD COLUMN deletionBatchId TEXT DEFAULT NULL")
                TaskSchema.create(db)
                TaskSchema.initialize(db)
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
                .addMigrations(
                    MIGRATION_1_2,
                    MIGRATION_2_3,
                    MIGRATION_3_4,
                    MIGRATION_4_5,
                    MIGRATION_5_6,
                    MIGRATION_6_7,
                    MIGRATION_7_8,
                    MIGRATION_8_9,
                    MIGRATION_9_10,
                )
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
