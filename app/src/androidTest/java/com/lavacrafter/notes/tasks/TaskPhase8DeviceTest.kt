// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.automation.TaskScaleFixture
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.data.backup.NoteLibraryBackupService
import com.lavacrafter.notes.data.tasks.*
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** File-backed Room/ZIP acceptance on Android, independent of any user's library. */
@RunWith(AndroidJUnit4::class)
class TaskPhase8DeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val name = "phase8-tasks-${UUID.randomUUID()}"
    private lateinit var db: AppDatabase
    private lateinit var root: File
    private val fixedClock = Clock.fixed(Instant.parse("2026-10-12T12:00:00Z"), ZoneId.of("UTC"))
    private fun open(databaseName: String = name) = Room.databaseBuilder(context, AppDatabase::class.java, databaseName)
        .addCallback(object : RoomDatabase.Callback() {
            override fun onCreate(database: androidx.sqlite.db.SupportSQLiteDatabase) { TaskSchema.initialize(database) }
        }).build()
    private fun repository(database: AppDatabase = db, time: TaskTime = TaskTime(fixedClock) { ZoneId.of("UTC") }) =
        TaskRepository(RoomTaskStore(database), time, libraryTargetResolvers(database.noteDao()))
    private fun files(directory: File = File(root, "notes")) = NoteContentFileStore(context, directory)
    private fun library(database: AppDatabase = db, fileStore: NoteContentFileStore = files()) = LibraryRepository(
        database.noteDao(), fileStore, AppPreferences(context), database, TaskTargetLifecycle(database), now = { fixedClock.millis() },
    )
    @Before fun before() {
        root = File(context.noBackupFilesDir, name).apply { mkdirs() }
        db = open()
    }
    @After fun after() { db.close(); context.deleteDatabase(name); root.deleteRecursively() }
    private fun metric(label: String, started: Long) = instrumentation.sendStatus(0, android.os.Bundle().apply {
        putString("stream", "PHASE8_TASKS $label elapsedMs=${SystemClock.elapsedRealtime() - started} pssKb=${android.os.Debug.getPss()}\n")
    })

    @Test fun thousandTaskGraphSurvivesQueriesBatchReopenAndFileDatabaseRestart() = runBlocking {
        val started = SystemClock.elapsedRealtime()
        val initial = TaskScaleFixture.snapshot()
        RoomTaskStore(db).transaction { initial to Unit }
        var repo = repository()
        assertEquals(initial, repo.snapshot())
        assertEquals(1000, initial.tasks.size); assertEquals(20, initial.boards.size); assertEquals(100, initial.tags.size)
        val projection = TaskProjection(repo.time)
        val active = initial.tasks.values.filter { it.deletedAtUtcMillis == null }.map { it.id }.toSet()
        initial.boards.keys.forEach { board ->
            val normal = projection.board(initial, board)
            val highlighted = projection.board(initial, board, highlight = DateHighlight.Today)
            assertEquals(normal.flatMap { it.tasks }.map { it.task.id }.toSet(), highlighted.flatMap { it.tasks }.map { it.task.id }.toSet())
            assertEquals(projection.filterTasks(initial, board).map { it.id }.toSet(), normal.flatMap { it.tasks }.map { it.task.id }.toSet())
        }
        assertEquals(active, projection.filterTasks(initial, "global").map { it.id }.toSet())
        assertTrue(projection.filterTasks(initial, "global", TaskFilter(search = "needle")).isNotEmpty())
        val selected = active.take(100).toSet()
        val beforeFailure = repo.snapshot()
        assertTrue(runCatching { repo.batch(selected, listOf(TaskBatchOperation.Complete, TaskBatchOperation.AddToBoard("missing"))) }.isFailure)
        assertEquals(beforeFailure, repo.snapshot())
        repo.batch(selected, listOf(TaskBatchOperation.Complete))
        val expected = repo.snapshot()
        assertTrue(selected.all { expected.isCompleted(it) })
        repeat(3) {
            db.close(); db = open(); repo = repository()
            assertEquals(expected, repo.snapshot())
            assertEquals(active, projection.filterTasks(repo.snapshot(), "global").map { it.id }.toSet())
        }
        repo.batch(selected, listOf(TaskBatchOperation.Reopen))
        val reopened = repo.snapshot()
        assertTrue(selected.all { !reopened.isCompleted(it) })
        assertEquals(initial.orders, reopened.orders)
        metric("scale-restart tasks=1000 boards=20 tags=100", started)
    }

    @Test fun scaleLinksFolderTrashExtractionAndAppendBackupKeepAllRelationships() = runBlocking {
        val started = SystemClock.elapsedRealtime()
        val sourceLibrary = library()
        val folder = sourceLibrary.ensureRootFolder("Phase8 source tree")
        val linked = sourceLibrary.createNote("Linked task note", folder)
        val prior = sourceLibrary.createNote("Previously deleted note", folder)
        val extracted = sourceLibrary.createNote("Extracted note", folder)
        sourceLibrary.deleteNote(requireNotNull(db.noteDao().getNoteById(prior)))
        val initial = TaskScaleFixture.snapshot(db.noteDao().getNoteById(linked)!!.uuid, db.noteDao().getFolderById(folder)!!.uuid)
        RoomTaskStore(db).transaction { initial to Unit }
        val repo = repository()
        val noteIdentity = requireNotNull(sourceLibrary.noteIdentity(linked))
        val dualTask = initial.references.groupBy { it.source.id }.entries.first { (_, links) ->
            links.count { it.target == noteIdentity } == 2 && initial.tasks.getValue(links.first().source.id).deletedAtUtcMillis == null
        }.key
        assertEquals(setOf(TaskLinkRoles.DESCRIPTION, TaskLinkRoles.MATERIAL), initial.references.filter { it.source.id == dualTask && it.target == noteIdentity }.map { it.role }.toSet())
        repo.complete(dualTask); assertTrue(repo.snapshot().isCompleted(dualTask))
        repo.reopen(dualTask); assertFalse(repo.snapshot().isCompleted(dualTask))
        sourceLibrary.deleteFolderSubtree(folder)
        assertEquals(TargetAvailability.IN_TRASH, libraryTargetResolvers(db.noteDao()).resolve(noteIdentity).availability)
        sourceLibrary.restoreNote(requireNotNull(db.noteDao().getNoteById(extracted)), null)
        val sourceSnapshot = repo.snapshot()
        val bytes = ByteArrayOutputStream().also { NoteLibraryBackupService(context, db, files()).exportTo(it) }.toByteArray()
        val targetName = "$name-imported"
        val target = open(targetName)
        val targetFiles = files(File(root, "imported-notes"))
        try {
            val targetRepo = repository(target)
            // Existing local metadata and roles deliberately differ from the source.
            targetRepo.renameBoard("global", "Do not replace local layout")
            targetRepo.setSort("global", TaskSort.TITLE)
            targetRepo.replaceRoles("status-2", "status-0")
            val local = targetRepo.snapshot()
            val result = NoteLibraryBackupService(context, target, targetFiles).importFrom(ByteArrayInputStream(bytes))
            assertEquals(1000, result.taskCount); assertEquals(1, result.trashedFolderCount)
            val imported = targetRepo.snapshot()
            assertEquals(local.roles, imported.roles)
            assertEquals(local.boards, imported.boards.filterKeys { it in local.boards })
            assertEquals(21, imported.boards.size)
            assertEquals(sourceSnapshot.references.size, imported.references.size)
            sourceSnapshot.tasks.values.forEach { original ->
                val copy = imported.tasks.values.single { it.title == original.title }
                assertEquals(original.copy(id = copy.id, previousStatusTagId = copy.previousStatusTagId), copy)
                assertEquals(sourceSnapshot.isCompleted(original.id), imported.isCompleted(copy.id))
                assertTrue(BoardMembership(imported.roles.globalBoardId, copy.id) in imported.memberships)
            }
            assertEquals(sourceSnapshot.orders.map { it.position }.sorted(), imported.orders.map { it.position }.sorted())
            val importedFolder = target.noteDao().getAllFoldersSnapshot().single()
            val ownBefore = target.noteDao().getAllNotesSnapshot().single { it.title == "Linked task note" }
            val priorBefore = target.noteDao().getAllNotesSnapshot().single { it.title == "Previously deleted note" }
            val extractedBefore = target.noteDao().getAllNotesSnapshot().single { it.title == "Extracted note" }
            assertEquals(importedFolder.deletionBatchId, ownBefore.deletionBatchId)
            assertNull(extractedBefore.folderId); assertNull(extractedBefore.deletedAt)
            val targetLibrary = library(target, targetFiles)
            targetLibrary.restoreFolderSubtree(importedFolder.id)
            assertNull(target.noteDao().getNoteById(ownBefore.id)!!.deletedAt)
            assertEquals(priorBefore, target.noteDao().getNoteById(priorBefore.id))
            targetLibrary.deleteFolderSubtree(importedFolder.id)
            targetLibrary.permanentlyDeleteFolderSubtree(importedFolder.id)
            assertEquals(extractedBefore, target.noteDao().getNoteById(extractedBefore.id))
            assertTrue(targetRepo.snapshot().references.all { it.invalidated })
            val invalidBytes = ByteArrayOutputStream().also { NoteLibraryBackupService(context, target, targetFiles).exportTo(it) }.toByteArray()
            val again = open("$name-again")
            try {
                NoteLibraryBackupService(context, again, files(File(root, "again-notes"))).importFrom(ByteArrayInputStream(invalidBytes))
                val restored = repository(again).snapshot()
                assertEquals(1000, restored.tasks.size)
                assertTrue(restored.references.all { it.invalidated && it.target.id.startsWith("missing:") })
            } finally { again.close(); context.deleteDatabase("$name-again") }
        } finally { target.close(); context.deleteDatabase(targetName) }
        metric("scale-folder-backup tasks=1000 boards=20 tags=100", started)
    }

    private class Preferences : TaskViewPreferenceStore {
        override val values = MutableStateFlow(TaskViewPreferences())
        override suspend fun selectBoard(boardId: String) { values.value = values.value.copy(selectedBoardId = boardId) }
        override suspend fun setView(boardId: String, value: TaskViewPreference) { values.value = values.value.copy(boards = values.value.boards + (boardId to value)) }
    }
    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
        .bufferedReader().use { it.readText().trim() }
    private suspend fun waitZone(zone: String) {
        withTimeout(15_000) { while (shell("getprop persist.sys.timezone") != zone || ZoneId.systemDefault().id != zone) delay(100) }
    }

    @Test fun actualSystemTimezoneBroadcastRefreshesTodayWithoutChangingUtcData() = runBlocking {
        Assume.assumeTrue("Opt-in device-settings suite required", InstrumentationRegistry.getArguments().getString("phase8DeviceSettings") == "true")
        val originalZone = shell("getprop persist.sys.timezone")
        val originalAuto = shell("settings get global auto_time_zone")
        val store = ViewModelStore()
        try {
            shell("settings put global auto_time_zone 0")
            shell("cmd alarm set-timezone UTC"); waitZone("UTC")
            val time = TaskTime(Clock.fixed(Instant.parse("2026-10-12T00:30:00Z"), ZoneId.of("UTC")))
            val repo = repository(time = time)
            val due = Instant.parse("2026-10-12T08:30:00Z").toEpochMilli()
            val task = repo.create(NewTask("Timezone witness", dueAtUtcMillis = due))
            repo.classifyBoard("global", TaskScopes.DATES)
            val vm = withContext(Dispatchers.Main) {
                TasksViewModel(repo, Preferences(), SavedStateHandle(), taskTimeSignals(context, time)).also { store.put("browser", it) }
            }
            withTimeout(15_000) { vm.state.first { !it.loading } }
            withContext(Dispatchers.Main) { vm.setHighlight(DateHighlight.Today) }
            withTimeout(15_000) { vm.state.first { state -> state.columns.flatMap { it.tasks }.any { it.task.id == task && it.highlighted } } }
            val before = repo.snapshot()
            shell("cmd alarm set-timezone America/Los_Angeles"); waitZone("America/Los_Angeles")
            val changed = withTimeout(15_000) { vm.state.first { state ->
                state.columns.firstOrNull()?.key == "date:2026-10-11" && state.columns.flatMap { it.tasks }.none { it.highlighted }
            } }
            assertTrue(changed.columns.first().tasks.isEmpty())
            assertEquals(before, repo.snapshot())
            withContext(Dispatchers.Main) { vm.setHighlight(DateHighlight.Selected(java.time.LocalDate.of(2026, 10, 12))) }
            withTimeout(15_000) { vm.state.first { it.columns.firstOrNull()?.key == "date:2026-10-12" } }
            shell("cmd alarm set-timezone UTC"); waitZone("UTC")
            assertEquals("2026-10-12", vm.state.value.session.highlight)
            assertEquals(due, repo.snapshot().tasks.getValue(task).dueAtUtcMillis)
            instrumentation.sendStatus(0, android.os.Bundle().apply { putString("stream", "PHASE8_TIMEZONE UTC->America/Los_Angeles->UTC today refreshed; selected date fixed; UTC unchanged\n") })
        } finally {
            withContext(Dispatchers.Main) { store.clear() }
            shell("cmd alarm set-timezone $originalZone")
            if (originalAuto == "null") shell("settings delete global auto_time_zone") else shell("settings put global auto_time_zone $originalAuto")
            waitZone(originalZone)
            assertEquals(originalAuto, shell("settings get global auto_time_zone"))
        }
    }
}
