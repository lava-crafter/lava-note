package com.lavacrafter.notes.tasks

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.data.tasks.*
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.editor.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Host-driven two-step acceptance. Do NOT run this through clearPackageData/Orchestrator. */
@RunWith(AndroidJUnit4::class)
class TaskEditorProcessRecoveryTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val args get() = InstrumentationRegistry.getArguments()
    private val token get() = requireNotNull(args.getString("draftRunId")).also { require(it.matches(Regex("[a-zA-Z0-9-]{1,80}"))) }
    private val sessionId get() = "phase3-process-$token"
    private val metadata get() = File(context.noBackupFilesDir, "$sessionId.fixture")
    private val source get() = "# Markdown raw 📝\n\n- [x] read-only\n".repeat(10_000)
    private suspend fun dependencies(): Triple<TaskRepository, TaskEditorViewModel, ViewModelStore> {
        val db = AppDatabase.getDatabase(context)
        val targets = libraryTargetResolvers(db.noteDao())
        val tasks = TaskRepository(RoomTaskStore(db), targets = targets)
        val library = LibraryRepository(db.noteDao(), NoteContentFileStore(context), AppPreferences(context), db, TaskTargetLifecycle(db))
        val store = ViewModelStore()
        val editor = withContext(Dispatchers.Main) {
            TaskEditorViewModel(tasks, FileTaskDraftStore(File(context.noBackupFilesDir, "tasks/drafts")), library,
                targets, SavedStateHandle(mapOf("taskId" to metadata.readText().trim(), "editor.sessionId" to sessionId)),
                libraryTargetChoices(db.noteDao()), TargetPresentations(emptyList())).also { store.put("editor", it) }
        }
        withTimeout(10_000) { editor.state.first { !it.loading } }
        assertNull(editor.state.value.error)
        return Triple(tasks, editor, store)
    }
    @Test fun prepareDraftBeforeHostTerminatesProcess() = runBlocking {
        assumeTrue(args.getString("draftRecoveryStep") == "prepare")
        val db = AppDatabase.getDatabase(context)
        val tasks = TaskRepository(RoomTaskStore(db), targets = libraryTargetResolvers(db.noteDao()))
        val id = tasks.create(NewTask("Process recovery baseline"))
        metadata.writeText(id)
        val (repository, editor, store) = dependencies()
        try {
            withContext(Dispatchers.Main) {
                editor.edit { it.copy(title = "Recovered draft title", description = source, descriptionFormat = TextFormat.MARKDOWN,
                    dueDateInput = "2026-", dueTimeInput = "unapplied") }
                editor.flushDraft()
            }
            assertEquals("Process recovery baseline", repository.snapshot().tasks.getValue(id).title)
            instrumentation.sendStatus(0, android.os.Bundle().apply {
                putString("stream", "PHASE3_DRAFT_PREPARED pid=${android.os.Process.myPid()} session=$sessionId\n")
            })
        } finally { withContext(Dispatchers.Main) { store.clear() } }
    }
    @Test fun assertDraftAfterHostRestartsProcess() = runBlocking {
        assumeTrue(args.getString("draftRecoveryStep") == "assert")
        assertTrue("Prepare fixture must survive host force-stop", metadata.exists())
        val (repository, editor, store) = dependencies()
        val id = metadata.readText().trim()
        try {
            val session = requireNotNull(editor.state.value.session)
            assertEquals("Recovered draft title", session.value.title)
            assertEquals(source, session.value.description)
            assertEquals(TextFormat.MARKDOWN, session.value.descriptionFormat)
            assertEquals("2026-", session.value.dueDateInput)
            assertEquals("unapplied", session.value.dueTimeInput)
            assertEquals("Process recovery baseline", session.baseline!!.title)
            assertEquals("Process recovery baseline", repository.snapshot().tasks.getValue(id).title)
            assertTrue(editor.state.value.dirty)
            instrumentation.sendStatus(0, android.os.Bundle().apply {
                putString("stream", "PHASE3_DRAFT_RECOVERED pid=${android.os.Process.myPid()} session=$sessionId\n")
            })
        } finally {
            withContext(Dispatchers.Main) { store.clear() }
            FileTaskDraftStore(File(context.noBackupFilesDir, "tasks/drafts")).clear(sessionId, Long.MAX_VALUE)
            repository.delete(setOf(id)); repository.permanentlyDelete(setOf(id))
            metadata.delete()
        }
    }

    @Test fun cleanupFailedDraftRecovery() = runBlocking {
        assumeTrue(args.getString("draftRecoveryStep") == "cleanup")
        FileTaskDraftStore(File(context.noBackupFilesDir, "tasks/drafts")).clear(sessionId, Long.MAX_VALUE)
        if (metadata.exists()) {
            val id = metadata.readText().trim()
            val db = AppDatabase.getDatabase(context)
            val repository = TaskRepository(RoomTaskStore(db), targets = libraryTargetResolvers(db.noteDao()))
            val task = repository.snapshot().tasks[id]
            if (task != null) {
                check(task.title == "Process recovery baseline") { "Refusing to clean unrelated task $id" }
                if (task.deletedAtUtcMillis == null) repository.delete(setOf(id))
                repository.permanentlyDelete(setOf(id))
            }
            metadata.delete()
        }
    }
}
