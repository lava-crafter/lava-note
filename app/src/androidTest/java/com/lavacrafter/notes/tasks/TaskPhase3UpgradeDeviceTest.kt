// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.data.tasks.RoomTaskStore
import com.lavacrafter.notes.data.tasks.TaskSchema
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class TaskPhase3UpgradeDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun prepareVersion9Database() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("phase3UpgradeStep") == "prepare")
        check(!context.getDatabasePath(NAME).exists()) { "Upgrade fixture already exists; do not overwrite it" }
        val db = Room.databaseBuilder(context, AppDatabase::class.java, NAME)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) { TaskSchema.initialize(db) }
            }).build()
        try {
            assertEquals("Preparation must use the actual version 9 application", 9, db.openHelper.writableDatabase.version)
            db.openHelper.readableDatabase.query("PRAGMA table_info(tasks)").use { cursor ->
                while (cursor.moveToNext()) assertNotEquals("materialsEnabled", cursor.getString(1))
            }
            db.noteDao().insertFolder(FolderEntity(1, "Retained folder"))
            db.noteDao().insertNote(NoteEntity(1, "Retained note", 1))
            val tasks = listOf(
                TaskRecord("empty", "Empty legacy", 1, 2, description = RAW, descriptionFormat = TextFormat.PLAIN),
                TaskRecord("body", "Material body", 1, 2, materials = BODY),
                TaskRecord("link", "Material link", 1, 2),
                TaskRecord("invalid", "Invalidated material link", 1, 2),
                TaskRecord("description-link", "Description link only", 1, 2),
                TaskRecord("trash", "Trashed material", 1, 2, materials = BODY, deletedAtUtcMillis = 3),
                TaskRecord("whitespace", "Nonempty material", 1, 2, materials = " \n"),
            ).associateBy { it.id }
            val references = setOf(
                ObjectReference("material", ObjectIdentity(ObjectKinds.TASK, "link"), ObjectIdentity(ObjectKinds.LEGACY_NOTE, "1"), TaskLinkRoles.MATERIAL),
                ObjectReference("invalidated", ObjectIdentity(ObjectKinds.TASK, "invalid"), ObjectIdentity(ObjectKinds.LEGACY_NOTE, "999"), TaskLinkRoles.MATERIAL, true),
                ObjectReference("description", ObjectIdentity(ObjectKinds.TASK, "description-link"), ObjectIdentity(ObjectKinds.LEGACY_NOTE, "1"), TaskLinkRoles.DESCRIPTION),
            )
            RoomTaskStore(db).transaction { before -> before.copy(
                tasks = tasks,
                boards = before.boards.mapValues { (_, board) -> board.copy(name = "User board") },
                memberships = tasks.keys.map { BoardMembership(before.roles.globalBoardId, it) }.toSet(),
                references = references,
            ) to Unit }
        } finally { db.close() }
        assertTrue(context.getDatabasePath(NAME).isFile)
    }

    /** Copies the version 9 fixture to [name], replacing any database there. */
    private fun copyVersion9Fixture(name: String) {
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        InstrumentationRegistry.getInstrumentation().context.assets.open("databases/ui-phase3-version9.db").use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        }
        android.database.sqlite.SQLiteDatabase.openDatabase(file.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use {
            assertEquals("Fixture must have been created by version 9", 9, it.version)
        }
    }

    private fun openUpgraded(name: String) = Room.databaseBuilder(context, AppDatabase::class.java, name)
        .addMigrations(AppDatabase.MIGRATION_9_10, AppDatabase.MIGRATION_10_11, AppDatabase.MIGRATION_11_12).build()

    /** Turns materials off through the editor, as a user would. */
    private suspend fun hideMaterials(repository: TaskRepository, id: String) {
        val base = com.lavacrafter.notes.tasks.editor.TaskEditValues.from(repository.snapshot(), id)
        val result = repository.saveEditor(com.lavacrafter.notes.tasks.editor.TaskEditorSession("hide-$id", id, "unused", baseline = base,
            value = base.copy(materialsEnabled = false)))
        assertTrue(result is com.lavacrafter.notes.tasks.editor.EditorCommit.Saved)
    }

    companion object {
        const val NAME = "ui-phase3-version9-upgrade.db"
        const val BACKUP_SOURCE_NAME = "ui-phase3-version9-backup-source.db"
        const val RAW = "# Original plain text\n**Keep bytes** 📝  \n"
        const val BODY = "# Materials\n[Guide](https://example.com)\n"
    }

    @Test fun upgradeVersion9AndPreserveHiddenMaterialsOnReopen() = runBlocking {
        copyVersion9Fixture(NAME)
        val db = openUpgraded(NAME)
        try {
            val store = RoomTaskStore(db)
            val before = store.snapshot()
            assertEquals(12, db.openHelper.readableDatabase.version)
            assertEquals(setOf("body", "link", "invalid", "trash", "whitespace"), before.tasks.values.filter { it.materialsEnabled }.map { it.id }.toSet())
            assertEquals(RAW, before.tasks.getValue("empty").description)
            assertTrue(before.tasks.values.all { it.descriptionFormat == TextFormat.MARKDOWN })
            assertEquals(3, before.references.size)
            assertEquals("Retained note", db.noteDao().getNoteById(1)?.title)
            assertEquals("User board", before.boards.getValue(before.roles.globalBoardId).name)
            val repository = TaskRepository(store, targets = com.lavacrafter.notes.data.tasks.libraryTargetResolvers(db.noteDao()))
            for (id in listOf("body", "link")) hideMaterials(repository, id)
            val copied = repository.copy("body", before.roles.globalBoardId)
            val copy = repository.snapshot().tasks.getValue(copied)
            assertFalse(copy.materialsEnabled)
            assertEquals(BODY, copy.materials)
            val fresh = repository.create(NewTask("New task", description = RAW, descriptionFormat = TextFormat.PLAIN))
            val task = repository.snapshot().tasks.getValue(fresh)
            assertFalse(task.materialsEnabled)
            assertEquals(TextFormat.MARKDOWN, task.descriptionFormat)
            assertEquals(RAW, task.description)
        } finally { db.close() }
        val reopened = openUpgraded(NAME)
        try { assertHiddenDataSurvives(RoomTaskStore(reopened).snapshot()) }
        finally { reopened.close() }
        val drafts = com.lavacrafter.notes.tasks.editor.FileTaskDraftStore(java.io.File(context.noBackupFilesDir, "ui-phase3-drafts"))
        drafts.save(com.lavacrafter.notes.tasks.editor.TaskEditorSession("visibility", creationId = "phase3-draft",
            value = com.lavacrafter.notes.tasks.editor.TaskEditValues(title = "Hidden draft", description = RAW,
                materials = BODY, materialsEnabled = false), revision = 1))
    }

    /**
     * The second half of the task-phase3-upgrade suite: reads what [upgradeVersion9AndPreserveHiddenMaterialsOnReopen]
     * left behind, in a new process. Skipped unless the suite passes phase3UpgradeVerify=true.
     */
    @Test fun verifyUpgradedDatabaseInNewProcess() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("phase3UpgradeVerify") == "true")
        val db = openUpgraded(NAME)
        try {
            assertEquals(12, db.openHelper.readableDatabase.version)
            assertHiddenDataSurvives(RoomTaskStore(db).snapshot())
        } finally { db.close() }
        val draft = com.lavacrafter.notes.tasks.editor.FileTaskDraftStore(java.io.File(context.noBackupFilesDir, "ui-phase3-drafts")).load("visibility")!!
        assertFalse(draft.value.materialsEnabled)
        assertEquals(BODY, draft.value.materials)
        assertEquals(RAW, draft.value.description)
    }

    /** Upgrades its own copy of the fixture, so it does not depend on the order the tests run in. */
    @Test fun upgradedLibraryBackupRoundTripPreservesExplicitHiddenMaterials() = runBlocking {
        copyVersion9Fixture(BACKUP_SOURCE_NAME)
        val source = openUpgraded(BACKUP_SOURCE_NAME)
        hideMaterials(TaskRepository(RoomTaskStore(source), targets = com.lavacrafter.notes.data.tasks.libraryTargetResolvers(source.noteDao())), "body")
        val target = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) { TaskSchema.initialize(db) }
            }).build()
        val directory = java.io.File(context.cacheDir, "ui-phase3-backup-${java.util.UUID.randomUUID()}")
        try {
            fun service(db: AppDatabase, name: String) = com.lavacrafter.notes.data.backup.NoteLibraryBackupService(
                context, db, NoteContentFileStore(context, java.io.File(directory, name)))
            val bytes = java.io.ByteArrayOutputStream().also { service(source, "source").exportTo(it) }.toByteArray()
            service(target, "target").importFrom(java.io.ByteArrayInputStream(bytes))
            val before = RoomTaskStore(source).snapshot()
            val after = RoomTaskStore(target).snapshot()
            before.tasks.values.forEach { original ->
                val restored = after.tasks.values.single { it.title == original.title }
                assertEquals(original.materialsEnabled, restored.materialsEnabled)
                assertEquals(original.description, restored.description)
                assertEquals(original.materials, restored.materials)
                assertEquals(TextFormat.MARKDOWN, restored.descriptionFormat)
            }
            assertEquals(before.references.size, after.references.size)
            assertFalse(after.tasks.values.single { it.title == "Material body" }.materialsEnabled)
        } finally { source.close(); target.close(); directory.deleteRecursively(); context.deleteDatabase(BACKUP_SOURCE_NAME) }
    }

    private fun assertHiddenDataSurvives(snapshot: TaskSnapshot) {
        assertFalse(snapshot.tasks.getValue("body").materialsEnabled)
        assertFalse(snapshot.tasks.getValue("link").materialsEnabled)
        assertEquals(BODY, snapshot.tasks.getValue("body").materials)
        assertEquals(3, snapshot.references.size)
        assertTrue(snapshot.references.any { it.source.id == "link" && it.role == TaskLinkRoles.MATERIAL })
        assertEquals(RAW, snapshot.tasks.getValue("empty").description)
        assertTrue(snapshot.tasks.values.any { it.title == "New task" && !it.materialsEnabled })
    }
}
