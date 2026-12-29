// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.lavacrafter.notes.data.backup

import androidx.room.Room
import androidx.room.RoomDatabase
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.data.tasks.*
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.editor.FileTaskDraftStore
import com.lavacrafter.notes.tasks.editor.TaskEditValues
import com.lavacrafter.notes.tasks.editor.TaskEditorSession
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.*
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
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TasksNoteLibraryBackupServiceTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var source: AppDatabase
    private lateinit var target: AppDatabase
    private lateinit var sourceRoot: File
    private lateinit var targetRoot: File
    private fun database() = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
        .addCallback(object : RoomDatabase.Callback() {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) { TaskSchema.initialize(db) }
        }).allowMainThreadQueries().build()

    @Before fun setUp() {
        source = database(); target = database()
        sourceRoot = Files.createTempDirectory("tasks-backup-source").toFile()
        targetRoot = Files.createTempDirectory("tasks-backup-target").toFile()
    }
    @After fun tearDown() {
        source.close(); target.close(); sourceRoot.deleteRecursively(); targetRoot.deleteRecursively()
    }
    private fun service(db: AppDatabase, root: File) = NoteLibraryBackupService(context, db, NoteContentFileStore(context, root))
    private suspend fun export(): ByteArray = ByteArrayOutputStream().also { service(source, sourceRoot).exportTo(it) }.toByteArray()
    private suspend fun import(bytes: ByteArray) = service(target, targetRoot).importFrom(ByteArrayInputStream(bytes))
    private suspend fun snapshot(db: AppDatabase) = RoomTaskStore(db).snapshot()
    /**
     * Inside an archive a reference names its note or folder by archive ID (`note.v1`), in the database by UUID
     * (`note.v2`); NoteLibraryBackupUuidTest checks that mapping. Here only the rest of each reference is compared.
     */
    private fun TaskSnapshot.targetsErased() = copy(references = references.map {
        it.copy(target = ObjectIdentity(it.target.kind.substringBefore('.'), ""))
    }.toSet())
    private suspend fun set(db: AppDatabase, state: TaskSnapshot) = RoomTaskStore(db).transaction { state to Unit }
    private fun manifest(bytes: ByteArray): NoteLibraryBackupManifest = ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: error("Missing manifest")
            if (entry.name == "manifest.pb") return@use ProtoBuf.decodeFromByteArray(NoteLibraryBackupManifest.serializer(), zip.readBytes())
        }
        @Suppress("UNREACHABLE_CODE") error("Missing manifest")
    }
    private fun zip(manifest: NoteLibraryBackupManifest, entries: Map<String, ByteArray> = emptyMap()): ByteArray =
        ByteArrayOutputStream().also { output ->
            ZipOutputStream(output).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.pb"))
                zip.write(ProtoBuf.encodeToByteArray(NoteLibraryBackupManifest.serializer(), manifest)); zip.closeEntry()
                entries.forEach { (name, bytes) -> zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
            }
        }.toByteArray()

    /** Includes retained inactive configuration, hidden columns, a nonmember's old order and stale reopen history. */
    private suspend fun fixture(): TaskSnapshot {
        val note = source.noteDao().insertNote(NoteEntity(title = "Linked", folderId = null))
        val folder = source.noteDao().insertFolder(FolderEntity(name = "Material"))
        val noteUuid = source.noteDao().getNoteById(note)!!.uuid
        val folderUuid = source.noteDao().getFolderById(folder)!!.uuid
        val initial = snapshot(source)
        val records = listOf(
            TaskRecord("one", "One", 100, 200, "# Body", TextFormat.MARKDOWN, "Material text", TextFormat.PLAIN, 1_789_999_999_000, true),
            TaskRecord("done", "Done", 300, 400, hasCompletionHistory = true, previousStatusTagId = "status-2"),
            TaskRecord("empty", "Empty history", 300, 400, hasCompletionHistory = true),
            TaskRecord("stale", "Stale history", 300, 400, hasCompletionHistory = true, previousStatusTagId = "deleted-status"),
            TaskRecord("trash", "Trash", 500, 600, dueAtUtcMillis = 1_789_123_456_789, deletedAtUtcMillis = 700),
        ).associateBy { it.id }
        val dates = TaskBoard("date-board", "Dates", TaskScopes.DATES, TaskSort.DUE)
        val categoryScope = TaskScopes.tags("category")
        val state = initial.copy(
            tasks = records,
            tags = initial.tags + ("category-1" to initial.tags.getValue("category-1").copy(enabled = false, color = "#123456")),
            boards = initial.boards + (dates.id to dates),
            configurations = setOf(BoardConfiguration("global", TaskScopes.tags("status"), "tag:status-1"),
                BoardConfiguration("global", categoryScope), BoardConfiguration(dates.id, dates.activeScope, "date:2026-10-12")),
            columns = initial.columns.map { it.copy(displayName = "Display ${it.position}", position = 10 - it.position) }.toSet() +
                TagColumn("global", "category", "category-1", "Hidden", 5),
            assignments = setOf(TaskTagAssignment("one", "status-1"), TaskTagAssignment("one", "category-0"), TaskTagAssignment("one", "category-1")) +
                listOf("done", "empty", "stale").map { TaskTagAssignment(it, initial.roles.completedTagId) },
            memberships = records.keys.map { BoardMembership("global", it) }.toSet() + BoardMembership("date-board", "one"),
            orders = setOf(TaskOrder("global", categoryScope, "tag:category-0", "one", 35),
                TaskOrder("date-board", TaskScopes.DATES, "undated", "trash", 25),
                TaskOrder("global", TaskScopes.tags("status"), "tag:status-1", "one", 7)),
            references = setOf(
                ObjectReference("description", ObjectIdentity(ObjectKinds.TASK, "one"), ObjectIdentity(ObjectKinds.NOTE, noteUuid), TaskLinkRoles.DESCRIPTION),
                ObjectReference("material", ObjectIdentity(ObjectKinds.TASK, "one"), ObjectIdentity(ObjectKinds.FOLDER, folderUuid), TaskLinkRoles.MATERIAL),
                ObjectReference("missing", ObjectIdentity(ObjectKinds.TASK, "trash"), ObjectIdentity(ObjectKinds.NOTE, noteUuid), TaskLinkRoles.MATERIAL, true),
            ),
        )
        set(source, state)
        return state
    }

    @Test fun oldArchiveWithoutVisibilityInfersMaterialsAndPreservesPlainDescriptionBytes() = runBlocking {
        val before = fixture()
        val current = manifest(export())
        val old = current.copy(taskLibrary = current.taskLibrary!!.copy(tasks = current.taskLibrary!!.tasks.map {
            it.copy(materialsEnabled = null, descriptionFormat = "PLAIN")
        }))
        val wire = zip(old)
        assertTrue(manifest(wire).taskLibrary!!.tasks.all { it.materialsEnabled == null })
        import(wire)
        val restored = snapshot(target)
        assertTrue(restored.tasks.values.single { it.title == "One" }.materialsEnabled)
        assertTrue(restored.tasks.values.single { it.title == "Trash" }.materialsEnabled)
        assertFalse(restored.tasks.values.single { it.title == "Done" }.materialsEnabled)
        before.tasks.values.forEach { task ->
            val imported = restored.tasks.values.single { it.title == task.title }
            assertEquals(task.description, imported.description)
            assertEquals(TextFormat.MARKDOWN, imported.descriptionFormat)
            assertEquals(task.materials, imported.materials)
        }
        assertEquals(before.references.size, restored.references.size)
    }

    @Test fun explicitHiddenMaterialsSurviveRoundTripAndMergeIntoExistingLibrary() = runBlocking {
        val before = fixture()
        val localRepo = TaskRepository(RoomTaskStore(target), targets = libraryTargetResolvers(target.noteDao()))
        val local = localRepo.create(NewTask("Keep local", materials = "local body", materialsEnabled = true))
        val bytes = export()
        assertTrue(manifest(bytes).taskLibrary!!.tasks.all { it.materialsEnabled == false })
        import(bytes)
        val restored = snapshot(target)
        assertTrue(restored.tasks.getValue(local).materialsEnabled)
        before.tasks.values.forEach { task ->
            val imported = restored.tasks.values.single { it.title == task.title }
            assertFalse(imported.materialsEnabled)
            assertEquals(task.materials, imported.materials)
        }
        assertEquals(before.references.size, restored.references.size)
        val reexport = ByteArrayOutputStream().also { service(target, targetRoot).exportTo(it) }.toByteArray()
        assertEquals(restored.targetsErased(), manifest(reexport).taskLibrary!!.toSnapshot().targetsErased())
    }

    @Test fun aRoundTripRestoresInitialConfigurationAndAllTaskRelations() = runBlocking {
        val before = fixture()
        val bytes = export()
        val archived = manifest(bytes)
        assertEquals(NOTE_LIBRARY_BACKUP_VERSION, archived.version)
        assertEquals(before.targetsErased(), requireNotNull(archived.taskLibrary).toSnapshot().targetsErased())
        val result = import(bytes)
        assertEquals(5, result.taskCount)
        val after = snapshot(target)
        assertEquals(2, after.boards.size) // Source global replaces the unmodified seed.
        assertNotEquals(before.roles.globalBoardId, after.roles.globalBoardId)
        assertEquals(before.groups.values.map { it.name }.toSet(), after.groups.values.map { it.name }.toSet())
        before.tasks.values.forEach { original ->
            val imported = after.tasks.values.single { it.title == original.title }
            assertEquals(original.copy(id = imported.id, previousStatusTagId = imported.previousStatusTagId), imported)
            assertEquals(before.isCompleted(original.id), after.isCompleted(imported.id))
            assertEquals(before.tagsFor(original.id).map { it.name }.toSet(), after.tagsFor(imported.id).map { it.name }.toSet())
            assertTrue(BoardMembership(after.roles.globalBoardId, imported.id) in after.memberships)
        }
        assertEquals(before.orders.map { it.position }.sorted(), after.orders.map { it.position }.sorted())
        assertEquals(before.columns.map { it.displayName }.sortedBy { it.orEmpty() }, after.columns.map { it.displayName }.sortedBy { it.orEmpty() })
        assertEquals(before.configurations.size, after.configurations.size)
        assertEquals(3, after.references.size)
        val invalid = after.references.single { it.invalidated }
        assertTrue(invalid.target.id.startsWith("missing:"))
        val linkedNote = target.noteDao().getAllNotesSnapshot().single()
        assertEquals(linkedNote.uuid, after.references.single { it.role == TaskLinkRoles.DESCRIPTION }.target.id)
        assertNotEquals(linkedNote.uuid, invalid.target.id)
        // Re-export must preserve stale histories and hidden/nonmember orders, not reject our own archive.
        val reexport = ByteArrayOutputStream().also { service(target, targetRoot).exportTo(it) }.toByteArray()
        assertEquals(after.targetsErased(), requireNotNull(manifest(reexport).taskLibrary).toSnapshot().targetsErased())
        val repository = TaskRepository(RoomTaskStore(target), targets = libraryTargetResolvers(target.noteDao()))
        val done = after.tasks.values.single { it.title == "Done" }
        repository.reopen(done.id)
        assertEquals("in progress", snapshot(target).tagsFor(done.id).single().name)
        val empty = after.tasks.values.single { it.title == "Empty history" }
        repository.reopen(empty.id)
        assertTrue(snapshot(target).tagsFor(empty.id).isEmpty())
        val stale = after.tasks.values.single { it.title == "Stale history" }
        repository.reopen(stale.id)
        assertEquals(setOf(after.roles.defaultTagId), snapshot(target).tagsFor(stale.id).map { it.id }.toSet())
    }

    @Test fun appendProtectsLocalRolesColorsDisabledTagsAndGlobalLayoutAcrossRepeatedImports() = runBlocking {
        fixture()
        val initial = snapshot(target)
        val local = initial.copy(
            roles = initial.roles.copy(completedTagId = "status-2"),
            tags = initial.tags + ("category-1" to initial.tags.getValue("category-1").copy(enabled = false, color = "local-color")),
            boards = initial.boards + ("global" to initial.boards.getValue("global").copy(name = "My global", sort = TaskSort.TITLE)),
            columns = initial.columns.filterNot { it.tagId == "status-0" }.toSet(),
        )
        set(target, local)
        val bytes = export()
        repeat(2) { import(bytes) }
        val after = snapshot(target)
        assertEquals(local.roles, after.roles)
        assertEquals(local.boards.getValue("global"), after.boards.getValue("global"))
        assertEquals(local.columns, after.columns.filter { it.boardId == "global" }.toSet())
        assertEquals("local-color", after.tags.getValue("category-1").color)
        assertFalse(after.tags.getValue("category-1").enabled)
        assertEquals(10, after.tasks.size)
        assertEquals(5, after.boards.size)
        after.tasks.values.filter { it.title == "Done" }.forEach { assertTrue(after.isCompleted(it.id)) }
        after.tasks.values.filter { it.title == "One" }.forEach { assertFalse(after.isCompleted(it.id)) }
        assertEquals(2, after.tags.values.count { it.groupId == "status" && it.name.startsWith("in progress (imported") })
    }

    @Test fun groupTypeConflictRenamesInsteadOfTruncatingMultiSelection() = runBlocking {
        fixture()
        val initial = snapshot(target)
        set(target, initial.copy(groups = initial.groups + ("category" to initial.groups.getValue("category").copy(selection = TagSelection.SINGLE))))
        import(export())
        val after = snapshot(target)
        val importedGroup = after.groups.values.single { it.name.startsWith("category (imported") }
        assertEquals(TagSelection.MULTIPLE, importedGroup.selection)
        assertEquals(TagSelection.SINGLE, after.groups.getValue("category").selection)
        val one = after.tasks.values.single { it.title == "One" }
        assertEquals(2, after.tagsFor(one.id).count { it.groupId == importedGroup.id })
    }

    @Test fun modifiedSeedLabelsWithoutTasksAreNotTreatedAsPristine() = runBlocking {
        fixture()
        val initial = snapshot(target)
        set(target, initial.copy(tags = initial.tags + ("category-0" to initial.tags.getValue("category-0").copy(color = "custom"))))
        import(export())
        val after = snapshot(target)
        assertEquals(initial.roles, after.roles)
        assertEquals("custom", after.tags.getValue("category-0").color)
        assertEquals(3, after.boards.size)
    }

    @Test fun completedNameCollisionDoesNotCompleteUncompletedImportedTask() = runBlocking {
        val initial = snapshot(source)
        val one = TaskRecord("one", "Not complete", 1, 2)
        set(source, initial.copy(
            tags = initial.tags + ("status-1" to initial.tags.getValue("status-1").copy(name = "local complete")),
            tasks = mapOf(one.id to one), assignments = setOf(TaskTagAssignment(one.id, "status-1")),
            memberships = setOf(BoardMembership("global", one.id)),
        ))
        val local = snapshot(target)
        set(target, local.copy(tags = local.tags + ("status-3" to local.tags.getValue("status-3").copy(name = "local complete"))))
        import(export())
        val after = snapshot(target)
        assertFalse(after.isCompleted(after.tasks.keys.single()))
        assertTrue(after.tagsFor(after.tasks.keys.single()).single().name.startsWith("local complete (imported"))
    }

    @Test fun deletedFolderBatchesAndExtractedObjectsRetainIndependentLifecycle() = runBlocking {
        val dao = source.noteDao()
        val parent = dao.insertFolder(FolderEntity(name = "Parent", deletedAt = 100, deletionBatchId = "batch"))
        val child = dao.insertFolder(FolderEntity(name = "Child", parentId = parent, deletedAt = 100, deletionBatchId = "batch"))
        val priorFolder = dao.insertFolder(FolderEntity(name = "Prior folder", parentId = parent, deletedAt = 50, deletionBatchId = "prior"))
        dao.insertFolder(FolderEntity(name = "Extracted folder"))
        val ownId = dao.insertNote(NoteEntity(title = "Own", folderId = child, deletedAt = 100, deletionBatchId = "batch"))
        NoteContentFileStore(context, sourceRoot).ensureNoteDir(ownId).resolve("preview.png").writeBytes(byteArrayOf(9))
        dao.insertNote(NoteEntity(title = "Prior", folderId = child, deletedAt = 40))
        dao.insertNote(NoteEntity(title = "Prior tree", folderId = priorFolder, deletedAt = 50, deletionBatchId = "prior"))
        dao.insertNote(NoteEntity(title = "Extracted note", folderId = null))
        val bytes = export()
        val result = import(bytes)
        assertEquals(3, result.trashedFolderCount)
        val importedFolders = target.noteDao().getAllFoldersSnapshot()
        val importedParent = importedFolders.single { it.name == "Parent" }
        assertNotEquals("batch", importedParent.deletionBatchId)
        val notes = target.noteDao().getAllNotesSnapshot()
        assertEquals(importedParent.deletionBatchId, notes.single { it.title == "Own" }.deletionBatchId)
        assertNotNull(notes.single { it.title == "Own" }.previewPath)
        val priorBefore = notes.single { it.title == "Prior" }
        val priorTreeBefore = notes.single { it.title == "Prior tree" }
        val repository = LibraryRepository(target.noteDao(), NoteContentFileStore(context, targetRoot), AppPreferences(context), target, TaskTargetLifecycle(target))
        repository.restoreFolderSubtree(importedParent.id)
        val after = target.noteDao().getAllNotesSnapshot()
        assertNull(after.single { it.title == "Own" }.deletedAt)
        assertEquals(priorBefore, after.single { it.title == "Prior" })
        assertEquals(priorTreeBefore, after.single { it.title == "Prior tree" })
        repository.deleteFolderSubtree(importedParent.id)
        repository.permanentlyDeleteFolderSubtree(importedParent.id)
        assertEquals(listOf("Extracted note"), target.noteDao().getAllNotesSnapshot().map { it.title })
        assertEquals(listOf("Extracted folder"), target.noteDao().getAllFoldersSnapshot().map { it.name })
    }

    @Test fun draftsNeverEnterTheArchiveOrImportedQueries() = runBlocking {
        fixture()
        // Real draft storage is outside both Room and the note file namespace.
        val draftDirectory = Files.createTempDirectory(context.noBackupFilesDir.toPath(), "phase7-drafts-").toFile()
        val drafts = FileTaskDraftStore(draftDirectory)
        val session = TaskEditorSession("phase7-draft", creationId = "uncommitted", value = TaskEditValues(title = "UNSAVED-DRAFT-MARKER"))
        drafts.save(session)
        try {
            val bytes = export()
            val names = mutableListOf<String>()
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                while (true) { val entry = zip.nextEntry ?: break; names += entry.name }
            }
            assertTrue(names.none { it.contains("draft") })
            assertFalse(requireNotNull(manifest(bytes).taskLibrary).tasks.any { it.title.contains("UNSAVED") })
            import(bytes)
            assertEquals(5, snapshot(target).tasks.size)
            assertEquals(session, drafts.load(session.sessionId)) // Export/import does not consume the draft either.
        } finally { draftDirectory.deleteRecursively() }
    }

    private suspend fun rejectsWithoutChanges(bad: NoteLibraryBackupManifest, entries: Map<String, ByteArray> = emptyMap()) {
        val tasksBefore = snapshot(target)
        val notesBefore = target.noteDao().getAllNotesSnapshot()
        val foldersBefore = target.noteDao().getAllFoldersSnapshot()
        fun files() = targetRoot.walkTopDown().filter { it.isFile }
            .associate { it.relativeTo(targetRoot).path to it.readBytes().toList() }
        fun directories() = targetRoot.walkTopDown().filter { it.isDirectory }.map { it.relativeTo(targetRoot).path }.toSet()
        // Where the import stages the archive's files before any note owns them.
        fun extractionCaches() = NoteContentFileStore(context, targetRoot).noteStagingRoot().listFiles().orEmpty()
            .map { it.name }.toSet()
        val filesBefore = files()
        val directoriesBefore = directories()
        val cacheBefore = extractionCaches()
        assertTrue(runCatching { import(zip(bad, entries)) }.isFailure)
        assertEquals(tasksBefore, snapshot(target))
        assertEquals(notesBefore, target.noteDao().getAllNotesSnapshot())
        assertEquals(foldersBefore, target.noteDao().getAllFoldersSnapshot())
        assertEquals(filesBefore, files())
        assertEquals(directoriesBefore, directories())
        assertEquals(cacheBefore, extractionCaches())
    }

    @Test fun illegalReferenceRollsBackCopiedFilesAndAllMetadata() = runBlocking {
        fixture()
        val existingId = target.noteDao().insertNote(NoteEntity(title = "Keep local files", folderId = null))
        NoteContentFileStore(context, targetRoot).ensureNoteDir(existingId).resolve("data.bin").writeText("Do not remove")
        val archive = manifest(export())
        val tasks = requireNotNull(archive.taskLibrary)
        val reference = tasks.references.first().copy(target = ArchivedObjectIdentity(ObjectKinds.LEGACY_NOTE, "99999"))
        rejectsWithoutChanges(archive.copy(taskLibrary = tasks.copy(references = listOf(reference))),
            mapOf("notes/${archive.notes.single().id}/page.bin" to byteArrayOf(1, 2, 3)))
    }

    @Test fun unknownKindsVersionsAndRolesFailWithoutBindingLocalObjects() = runBlocking {
        fixture()
        val archive = manifest(export())
        val tasks = requireNotNull(archive.taskLibrary)
        val reference = tasks.references.first()
        for (bad in listOf(
            tasks.copy(version = 2),
            tasks.copy(references = listOf(reference.copy(target = ArchivedObjectIdentity("attachment", "1"), invalidated = true))),
            tasks.copy(references = listOf(reference.copy(source = ArchivedObjectIdentity("note", "one")))),
            tasks.copy(references = listOf(reference.copy(role = "future-role"))),
        )) rejectsWithoutChanges(archive.copy(taskLibrary = bad))
        rejectsWithoutChanges(archive.copy(version = NOTE_LIBRARY_BACKUP_VERSION + 1))
        rejectsWithoutChanges(archive.copy(taskLibrary = null))
    }

    @Test fun targetRemappingUsesAdapterIdentitiesWithoutAssumingNumericNoteIds() = runBlocking {
        val before = fixture()
        val futureTarget = ObjectIdentity("future-attachment", "opaque-asset-id")
        val adaptedTarget = ObjectIdentity("future-attachment", "new-opaque-asset-id")
        val state = before.copy(references = setOf(ObjectReference("future-reference",
            ObjectIdentity(ObjectKinds.TASK, "one"), futureTarget, TaskLinkRoles.MATERIAL)))
        // The current protocol deliberately rejects this kind. A future decoder/target adapter
        // can enable it without changing task relation remapping or borrowing note IDs.
        assertTrue(runCatching { state.toArchive().toSnapshot() }.isFailure)
        val merged = TaskBackupMerger.merge(snapshot(target), state, false, mapOf(futureTarget to adaptedTarget))
        assertEquals(adaptedTarget, merged.references.single().target)
        assertNotEquals("future-reference", merged.references.single().id)
        assertEquals(merged.tasks.values.single { it.title == "One" }.id, merged.references.single().source.id)
    }

    @Test fun singleSelectionDuplicatesAndInvalidScopeFailAtomically() = runBlocking {
        fixture()
        val archive = manifest(export())
        val tasks = requireNotNull(archive.taskLibrary)
        for (bad in listOf(
            tasks.copy(assignments = tasks.assignments + ArchivedAssignment("one", "status-0")),
            tasks.copy(tasks = tasks.tasks + tasks.tasks.first()),
            tasks.copy(memberships = tasks.memberships + tasks.memberships.first()),
            tasks.copy(orders = tasks.orders + ArchivedOrder("global", "dates", "date:not-a-date", "one", 4)),
            tasks.copy(configurations = tasks.configurations.map { it.copy(defaultColumnKey = "tag:missing") }),
            tasks.copy(references = tasks.references + tasks.references.first().copy(id = "duplicate-edge")),
        )) rejectsWithoutChanges(archive.copy(taskLibrary = bad))
    }

    @Test fun invalidTreesDuplicateLibraryIdsAndZipEscapeFailBeforeCommit() = runBlocking {
        fixture()
        val archive = manifest(export())
        for (bad in listOf(
            archive.copy(folders = listOf(ArchivedFolder(1, "Cycle", 1))),
            archive.copy(folders = archive.folders + archive.folders.first()),
            archive.copy(notes = archive.notes + archive.notes.first()),
            archive.copy(folders = listOf(ArchivedFolder(1, "Deleted", deletedAt = 1)), notes = listOf(ArchivedNote(1, "Active", 1, 1))),
            archive.copy(folders = (1L..11L).map { ArchivedFolder(it, "Level $it", if (it == 1L) null else it - 1) }),
        )) rejectsWithoutChanges(bad)
        rejectsWithoutChanges(archive, mapOf("notes/../escape" to byteArrayOf(1)))
    }

    @Test fun zipWritingHappensAfterMetadataTransactionAndUsesCapturedSnapshot() = runBlocking {
        fixture()
        val captured = snapshot(source)
        var firstWrite = true
        val bytes = ByteArrayOutputStream()
        val stream = object : java.io.OutputStream() {
            override fun write(value: Int) { write(byteArrayOf(value.toByte()), 0, 1) }
            override fun write(data: ByteArray, offset: Int, length: Int) {
                if (firstWrite) {
                    firstWrite = false
                    assertFalse(source.inTransaction())
                    runBlocking { set(source, captured.copy(boards = captured.boards +
                        (captured.roles.globalBoardId to captured.boards.getValue(captured.roles.globalBoardId).copy(name = "Changed after snapshot")))) }
                }
                bytes.write(data, offset, length)
            }
        }
        service(source, sourceRoot).exportTo(stream)
        assertFalse(firstWrite)
        assertEquals(captured.targetsErased(), requireNotNull(manifest(bytes.toByteArray()).taskLibrary).toSnapshot().targetsErased())
        assertEquals("Changed after snapshot", snapshot(source).boards.getValue(captured.roles.globalBoardId).name)
    }

    private fun TaskSnapshot.groupNames() = groups.values.map { it.name }
    private fun TaskSnapshot.tagNames() = tags.values.map { it.name }

    @Test fun tagsAndGroupsAreRestoredInTheOrderTheyWereShownIn() = runBlocking {
        val before = snapshot(source).let { initial ->
            initial.copy(
                groups = initial.groups.mapValues { (_, group) -> group.copy(position = 7 - group.position) },
                tags = initial.tags.mapValues { (_, tag) -> tag.copy(position = 100 - 3 * tag.position) },
            )
        }
        set(source, before)
        import(export())
        val after = snapshot(target)
        assertFalse("status" in after.groups)
        assertEquals(listOf("category", "status"), after.groupNames())
        assertEquals(TaskDefaults.snapshot().tagNames().reversed(), after.tagNames())
    }

    /** Archives never had a position: older versions wrote the lists as they showed them. */
    @Test fun anArchiveIsOrderedByItsLists() = runBlocking {
        val archive = ArchivedTaskLibrary(
            statusGroupId = "s", completedTagId = "a", defaultTagId = "z", globalBoardId = "g",
            groups = listOf(ArchivedGroup("x", "Priority", "SINGLE"), ArchivedGroup("s", "Status", "SINGLE")),
            tags = listOf(ArchivedTag("m", "x", "low"), ArchivedTag("z", "s", "open"), ArchivedTag("k", "x", "middle"),
                ArchivedTag("a", "s", "closed"), ArchivedTag("b", "x", "high")),
            boards = listOf(ArchivedBoard("g", "All", TaskScopes.tags("s"))),
            configurations = listOf(ArchivedConfiguration("g", TaskScopes.tags("s"))),
        )
        val current = manifest(export())
        val bytes = zip(current.copy(taskLibrary = archive))
        val tags = listOf("low", "open", "middle", "closed", "high")
        import(bytes)
        assertEquals(listOf("Priority", "Status"), snapshot(target).groupNames())
        assertEquals(tags, snapshot(target).tagNames())

        // Into a library in use: what is there stays in place, and the rest follows as in the archive.
        val initial = snapshot(source)
        val category = initial.groups.getValue("category")
        set(source, initial.copy(
            groups = initial.groups + ("category" to category.copy(position = 9)),
            tags = initial.tags + ("status-2" to initial.tags.getValue("status-2").copy(name = "Open", position = 50)),
        ))
        val local = snapshot(source)
        service(source, sourceRoot).importFrom(ByteArrayInputStream(bytes))
        val merged = snapshot(source)
        assertEquals(local.groups.values.toList(), merged.groups.values.take(2))
        assertEquals(local.tags.values.toList(), merged.tags.values.take(local.tags.size))
        assertEquals(listOf("Priority"), merged.groupNames().drop(2))
        assertEquals(listOf("low", "middle", "high"), merged.tagNames().drop(local.tags.size))
    }

    /** Tasks from another device can link to notes that are not here. */
    @Test fun aLinkToWhatThisDeviceDoesNotHaveIsRestoredAsMissing() = runBlocking {
        val state = fixture()
        fun link(id: String, target: ObjectIdentity) = ObjectReference(id, ObjectIdentity(ObjectKinds.TASK, "one"), target, TaskLinkRoles.MATERIAL)
        val noteId = source.noteDao().getAllNotesSnapshot().single().id
        val note = state.references.first { it.id == "description" }.target
        set(source, state.copy(references = state.references + link("own", note) + link("elsewhere", ObjectIdentity(ObjectKinds.NOTE, java.util.UUID.randomUUID().toString())) +
            // The local ID of a note of another device, which is also the ID of a note in the archive.
            link("legacy", ObjectIdentity(ObjectKinds.LEGACY_NOTE, noteId.toString()))))
        import(export())
        val restored = snapshot(target).references
        assertEquals(6, restored.size)
        assertEquals(3, restored.count { it.invalidated })
        assertEquals(3, restored.count { !it.invalidated })
    }
}
