// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.data.tasks.*
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.editor.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.nio.file.Files
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24])
class TaskEditorViewModelTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var db: AppDatabase
    private lateinit var repo: TaskRepository
    private lateinit var library: LibraryRepository
    private lateinit var targets: TargetResolvers
    private lateinit var draftStore: TaskDraftStore
    private val root = Files.createTempDirectory("editor-vm").toFile()
    private val vms = ViewModelStore()
    private var next = 0
    @Before fun before() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).addCallback(object : androidx.room.RoomDatabase.Callback() {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) { TaskSchema.initialize(db) }
        }).allowMainThreadQueries().build()
        targets = libraryTargetResolvers(db.noteDao())
        repo = TaskRepository(RoomTaskStore(db), targets = targets)
        library = LibraryRepository(db.noteDao(), NoteContentFileStore(context, root.resolve("notes")), AppPreferences(context), db, TaskTargetLifecycle(db))
        draftStore = FileTaskDraftStore(root.resolve("drafts"))
    }
    @After fun after() { vms.clear(); db.close(); root.deleteRecursively() }
    private suspend fun uuid(noteId: Long) = requireNotNull(db.noteDao().getNoteById(noteId)).uuid
    private fun vm(handle: SavedStateHandle = SavedStateHandle(), store: TaskDraftStore = draftStore, repository: TaskRepository = repo) =
        TaskEditorViewModel(repository, store, library, targets, handle, libraryTargetChoices(db.noteDao()), TargetPresentations(emptyList()))
            .also { vms.put("vm-${next++}", it) }
    private suspend fun await(condition: suspend () -> Boolean) {
        withTimeout(10_000) { while (!condition()) { shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS); delay(1) } }
    }
    private suspend fun loaded(vm: TaskEditorViewModel) { await { !vm.state.value.loading }; assertNull(vm.state.value.error) }

    @Test fun recreatedViewModelRecoversRawTextFormatsAndBaselineWithoutFormalWrite() = runBlocking {
        val id = repo.create(NewTask("Original"))
        val handle = SavedStateHandle(mapOf("taskId" to id))
        val first = vm(handle); loaded(first)
        first.edit { it.copy(title = "Changed", description = "# source", descriptionFormat = TextFormat.MARKDOWN,
            dueDateInput = "2026-", dueTimeInput = "invalid time") }
        first.flushDraft()
        assertEquals("Original", repo.snapshot().tasks[id]!!.title)
        val restored = vm(SavedStateHandle(mapOf("taskId" to id, "editor.sessionId" to handle.get<String>("editor.sessionId"))))
        loaded(restored)
        assertEquals(first.state.value.session, restored.state.value.session)
        assertTrue(restored.state.value.dirty)
    }
    @Test fun sidebarPrefillCreatesIndependentTaskInGlobalAndChosenBoardAndRecoversDraft() = runBlocking {
        val noteId = library.createNote("Sidebar note", null)
        val boardId = repo.createBoard("Sidebar board", TaskScopes.tags(repo.snapshot().roles.statusGroupId))
        val handle = SavedStateHandle(mapOf("boardId" to boardId,
            "prefillTargetKind" to ObjectKinds.NOTE, "prefillTargetId" to uuid(noteId)))
        val first = vm(handle); loaded(first)
        val link = first.state.value.session!!.value.links.single()
        assertEquals(ObjectIdentity(ObjectKinds.NOTE, uuid(noteId)), link.target)
        assertEquals(TaskLinkRoles.DESCRIPTION, link.role)
        assertTrue(repo.snapshot().tasks.isEmpty())
        first.edit { it.copy(title = "Created from note") }; first.flushDraft()
        val restored = vm(SavedStateHandle(mapOf("editor.sessionId" to handle.get<String>("editor.sessionId"))))
        loaded(restored)
        assertEquals(first.state.value.session, restored.state.value.session)
        restored.flushPending()
        await { !restored.state.value.busy && restored.state.value.session!!.taskId != null }
        val id = restored.state.value.session!!.taskId!!
        val snapshot = repo.snapshot()
        assertEquals(setOf(snapshot.roles.globalBoardId, boardId), snapshot.memberships.filter { it.taskId == id }.map { it.boardId }.toSet())
        assertEquals(link.target, snapshot.references.single().target)
        repo.complete(id); assertTrue(repo.snapshot().isCompleted(id))
        repo.reopen(id); assertFalse(repo.snapshot().isCompleted(id))
        assertNotNull(db.noteDao().getNoteById(noteId))
    }
    @Test fun navigationImmediatelySavesAndCloseNeedsNoConfirmation() = runBlocking {
        val note = library.createNote("Note", null)
        val id = repo.create(NewTask("Task", links = listOf(TaskLinkInput(ObjectIdentity(ObjectKinds.NOTE, uuid(note)), TaskLinkRoles.MATERIAL))))
        val editor = vm(SavedStateHandle(mapOf("taskId" to id))); loaded(editor)
        editor.edit { it.copy(description = "Draft") }
        editor.requestLeave(EditorAction.OpenTarget(editor.state.value.session!!.value.links.single()))
        val opened = async { editor.events.first { it is TaskEditorEvent.OpenTarget } }
        await { opened.isCompleted }
        assertEquals("Draft", repo.snapshot().tasks.getValue(id).description)
        editor.edit { it.copy(title = "Immediate close") }
        editor.requestLeave(EditorAction.Close)
        val closed = async { editor.events.first { it == TaskEditorEvent.Closed } }
        await { closed.isCompleted }
        assertEquals("Immediate close", repo.snapshot().tasks.getValue(id).title)
        assertNull(draftStore.load(editor.state.value.session!!.sessionId))
        assertFalse(editor.state.value.dirty)
    }
    @Test fun closingUncreatedTaskKeepsItsLinkedLibraryNoteAndDraft() = runBlocking {
        val editor = vm(); loaded(editor)
        editor.createLinkedNote("Independent", null, TaskLinkRoles.DESCRIPTION)
        await { editor.state.value.session!!.value.links.size == 1 && !editor.state.value.busy }
        val link = editor.state.value.session!!.value.links.single()
        val id = requireNotNull(db.noteDao().getNoteByUuid(link.target.id)).id
        editor.requestLeave(EditorAction.Close)
        val closed = async { editor.events.first { it == TaskEditorEvent.Closed } }
        await { closed.isCompleted }
        assertNotNull(draftStore.load(editor.state.value.session!!.sessionId))
        assertTrue(repo.snapshot().tasks.isEmpty())
        assertNotNull(db.noteDao().getNoteById(id))
        assertTrue(root.resolve("notes/$id").exists())
    }
    @Test fun conflictStopsFormalWritesAndExplicitReloadUsesLatest() = runBlocking {
        val id = repo.create(NewTask("Original"))
        val editor = vm(SavedStateHandle(mapOf("taskId" to id))); loaded(editor)
        editor.edit { it.copy(title = "Mine") }
        repo.updateContent(id, TaskContent("Other", "", TextFormat.PLAIN, "", TextFormat.PLAIN, false))
        editor.flushPending()
        await { "title" in editor.state.value.conflicts }
        assertEquals("Mine", editor.state.value.session!!.value.title)
        assertEquals("Other", repo.snapshot().tasks[id]!!.title)
        assertTrue(editor.state.value.dirty)
        editor.reloadLatest()
        await { editor.state.value.session?.value?.title == "Other" && !editor.state.value.loading }
        assertFalse(editor.state.value.dirty)
    }
    @Test fun corruptRecoveryIsVisibleAndRequiresExplicitReload() = runBlocking {
        val broken = object : TaskDraftStore {
            var cleared = false
            override suspend fun load(sessionId: String): TaskEditorSession? { if (!cleared) error("Corrupt draft"); return null }
            override suspend fun recover(taskId: String?, boardId: String?, prefillTarget: ObjectIdentity?,
                columnKey: String?, excluding: Set<String>, library: TaskSnapshot?): TaskEditorSession? = null
            override suspend fun save(session: TaskEditorSession) = Unit
            override suspend fun clear(sessionId: String, throughRevision: Long) { cleared = true }
            override suspend fun purgeOlderThan(cutoffMillis: Long, liveSessions: () -> Set<String>) = 0
        }
        val editor = vm(store = broken)
        await { editor.state.value.error != null }
        assertNull(editor.state.value.session)
        assertTrue(repo.snapshot().tasks.isEmpty())
        editor.reloadLatest()
        await { editor.state.value.session != null && !editor.state.value.loading }
        loaded(editor)
        assertNotNull(editor.state.value.session)
    }
    @Test fun unsafeWebLinkNeverEmitsBrowserEventAndDeletedTargetCannotOpen() = runBlocking {
        val id = repo.create(NewTask("Task"))
        val editor = vm(SavedStateHandle(mapOf("taskId" to id))); loaded(editor)
        editor.requestLeave(EditorAction.OpenWebLink("javascript:alert(1)"))
        await { editor.state.value.error != null }
        editor.dismissError()
        val note = library.createNote("Gone", null)
        library.deleteNote(requireNotNull(db.noteDao().getNoteById(note)))
        editor.requestLeave(EditorAction.OpenTarget(EditorLink(target = ObjectIdentity(ObjectKinds.NOTE, uuid(note)), role = TaskLinkRoles.MATERIAL)))
        await { editor.state.value.error != null }
        assertEquals("Target is unavailable", editor.state.value.error)
    }
    @Test fun closingFailedRecoveryDoesNotEraseUnloadedDraft() = runBlocking {
        var cleared = false
        val broken = object : TaskDraftStore {
            override suspend fun load(sessionId: String): TaskEditorSession? = error("Unknown draft version")
            override suspend fun recover(taskId: String?, boardId: String?, prefillTarget: ObjectIdentity?,
                columnKey: String?, excluding: Set<String>, library: TaskSnapshot?): TaskEditorSession? = null
            override suspend fun save(session: TaskEditorSession) = Unit
            override suspend fun clear(sessionId: String, throughRevision: Long) { cleared = true }
            override suspend fun purgeOlderThan(cutoffMillis: Long, liveSessions: () -> Set<String>) = 0
        }
        val editor = vm(store = broken)
        await { editor.state.value.error != null }
        editor.requestLeave(EditorAction.Close)
        val event = async { editor.events.first() }
        await { event.isCompleted }
        assertEquals(TaskEditorEvent.Closed, event.await())
        assertFalse(cleared)
    }
    private class ControlledStore(private val delegate: TaskStore) : TaskStore by delegate {
        var pause = false
        var fail = false
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var writes = 0
        var active = 0
        var maxActive = 0
        override suspend fun <T> transaction(block: suspend (TaskSnapshot) -> Pair<TaskSnapshot, T>): T {
            active++; maxActive = maxOf(active, maxActive)
            try {
                writes++
                if (fail) error("Injected storage failure")
                val result = delegate.transaction(block)
                if (pause) { started.complete(Unit); release.await() }
                return result
            } finally { active-- }
        }
    }
    @Test fun debounceWaits500msAndContinuousInputResetsIt() = runBlocking {
        val id = repo.create(NewTask("Original"))
        val controlled = ControlledStore(RoomTaskStore(db))
        val editor = vm(SavedStateHandle(mapOf("taskId" to id)), repository = TaskRepository(controlled, targets = targets)); loaded(editor)
        editor.edit { it.copy(title = "First") }
        shadowOf(Looper.getMainLooper()).idleFor(499, TimeUnit.MILLISECONDS)
        assertEquals(0, controlled.writes)
        editor.edit { it.copy(title = "Latest") }
        shadowOf(Looper.getMainLooper()).idleFor(499, TimeUnit.MILLISECONDS)
        assertEquals(0, controlled.writes)
        await { repo.snapshot().tasks.getValue(id).title == "Latest" && !editor.state.value.saving }
        assertEquals(1, controlled.writes)
    }
    @Test fun typingDuringSlowSavePreservesNewTitleDateLinksAndMaterialsThenSerializesNextSave() = runBlocking {
        val id = repo.create(NewTask("Original"))
        val note = library.createNote("Linked during save", null)
        val controlled = ControlledStore(RoomTaskStore(db)).apply { pause = true }
        val editor = vm(SavedStateHandle(mapOf("taskId" to id)), repository = TaskRepository(controlled, targets = targets)); loaded(editor)
        editor.edit { it.copy(title = "First") }
        await { controlled.started.isCompleted }
        assertTrue(editor.state.value.saving)
        assertFalse(editor.state.value.busy)
        val noteUuid = uuid(note)
        editor.edit { it.copy(title = "Second", description = "**new**", materials = "hidden", materialsEnabled = false,
            dueDateInput = "2026-10-20", dueTimeInput = "09:15",
            links = listOf(EditorLink(target = ObjectIdentity(ObjectKinds.NOTE, noteUuid), role = TaskLinkRoles.MATERIAL))) }
        shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)
        assertEquals("Second", editor.state.value.session!!.value.title)
        controlled.release.complete(Unit)
        await { repo.snapshot().tasks.getValue(id).title == "Second" && !editor.state.value.dirty && !editor.state.value.saving }
        val task = repo.snapshot().tasks.getValue(id)
        assertEquals("**new**", task.description)
        assertEquals("hidden", task.materials)
        assertFalse(task.materialsEnabled)
        assertEquals("2026-10-20", repo.time.dateOf(task.dueAtUtcMillis!!).toString())
        assertEquals(ObjectIdentity(ObjectKinds.NOTE, uuid(note)), repo.snapshot().references.single().target)
        assertEquals(1, controlled.maxActive)
        assertEquals(2, controlled.writes)
    }
    @Test fun closeDuringFirstSaveKeepsNewestInputAndNeverCreatesTwice() = runBlocking {
        val controlled = ControlledStore(RoomTaskStore(db)).apply { pause = true }
        val editor = vm(repository = TaskRepository(controlled, targets = targets)); loaded(editor)
        editor.edit { it.copy(title = "First new") }
        await { controlled.started.isCompleted }
        editor.edit { it.copy(title = "Newest before close") }
        editor.requestLeave(EditorAction.Close)
        controlled.release.complete(Unit)
        val closed = async { editor.events.first { it == TaskEditorEvent.Closed } }
        await { closed.isCompleted }
        assertEquals("Newest before close", repo.snapshot().tasks.values.single().title)
        assertNull(draftStore.load(editor.state.value.session!!.sessionId))
        assertEquals(1, controlled.maxActive)
    }
    @Test fun emptyTitleAndInvalidDateCloseAndRecoverThroughFreshNormalEntry() = runBlocking {
        val id = repo.create(NewTask("Original"))
        val editor = vm(SavedStateHandle(mapOf("taskId" to id))); loaded(editor)
        editor.edit { it.copy(title = "", description = "Keep all text", dueDateInput = "2026-", dueTimeInput = "bad") }
        editor.requestLeave(EditorAction.Close)
        val closed = async { editor.events.first { it == TaskEditorEvent.Closed } }
        await { closed.isCompleted }
        val fresh = vm(SavedStateHandle(mapOf("taskId" to id))); loaded(fresh)
        assertNotEquals(editor.state.value.session!!.creationId, id)
        assertEquals(editor.state.value.session, fresh.state.value.session)
        assertEquals("Original", repo.snapshot().tasks.getValue(id).title)
        fresh.edit { it.copy(title = "Valid title") }
        fresh.flushPending()
        assertEquals(EditorSaveStatus.INVALID, fresh.state.value.saveStatus)
        assertEquals("Original", repo.snapshot().tasks.getValue(id).title)
    }
    @Test fun failureAllowsCloseAndDraftCanBeSavedAfterFreshEntry() = runBlocking {
        val id = repo.create(NewTask("Original"))
        val controlled = ControlledStore(RoomTaskStore(db)).apply { fail = true }
        val editor = vm(SavedStateHandle(mapOf("taskId" to id)), repository = TaskRepository(controlled, targets = targets)); loaded(editor)
        editor.edit { it.copy(description = "Survive failure") }
        editor.requestLeave(EditorAction.Close)
        val closed = async { editor.events.first { it == TaskEditorEvent.Closed } }
        await { closed.isCompleted }
        assertEquals(EditorSaveStatus.FAILED, editor.state.value.saveStatus)
        val fresh = vm(SavedStateHandle(mapOf("taskId" to id))); loaded(fresh)
        fresh.flushPending()
        assertEquals("Survive failure", repo.snapshot().tasks.getValue(id).description)
    }
    @Test fun conflictAllowsCloseAndRestoresDraftWithoutOverwritingOtherWriter() = runBlocking {
        val id = repo.create(NewTask("Original"))
        val editor = vm(SavedStateHandle(mapOf("taskId" to id))); loaded(editor)
        editor.edit { it.copy(title = "Mine") }
        repo.updateContent(id, TaskContent("Other", "", TextFormat.MARKDOWN, "", TextFormat.PLAIN, false))
        editor.requestLeave(EditorAction.Close)
        val closed = async { editor.events.first { it == TaskEditorEvent.Closed } }
        await { closed.isCompleted }
        val fresh = vm(SavedStateHandle(mapOf("taskId" to id))); loaded(fresh)
        fresh.flushPending()
        assertEquals("Mine", fresh.state.value.session!!.value.title)
        assertEquals(setOf("title"), fresh.state.value.conflicts)
        assertEquals("Other", repo.snapshot().tasks.getValue(id).title)
    }
    @Test fun sameBoardResumesUncreatedDraftOtherBoardAndPrefillStayIndependentAndBlankIsDiscarded() = runBlocking {
        val board = repo.createBoard("Other", TaskScopes.tags(repo.snapshot().roles.statusGroupId))
        val first = vm(SavedStateHandle(mapOf("boardId" to board))); loaded(first)
        first.edit { it.copy(description = "Unfinished without title") }
        first.requestLeave(EditorAction.Close)
        val closed = async { first.events.first { it == TaskEditorEvent.Closed } }
        await { closed.isCompleted }
        val blank = vm(); loaded(blank)
        assertEquals("", blank.state.value.session!!.value.description)
        blank.requestLeave(EditorAction.Close)
        val blankClosed = async { blank.events.first { it == TaskEditorEvent.Closed } }
        await { blankClosed.isCompleted }
        assertNull(draftStore.load(blank.state.value.session!!.sessionId))
        val note = library.createNote("Context", null)
        val sidebar = vm(SavedStateHandle(mapOf("boardId" to board, "prefillTargetKind" to ObjectKinds.NOTE, "prefillTargetId" to uuid(note)))); loaded(sidebar)
        assertEquals("", sidebar.state.value.session!!.value.description)
        val fresh = vm(SavedStateHandle(mapOf("boardId" to board))); loaded(fresh)
        assertEquals(first.state.value.session!!.creationId, fresh.state.value.session!!.creationId)
        assertEquals("Unfinished without title", fresh.state.value.session!!.value.description)
        fresh.edit { it.copy(title = "Created once") }
        fresh.flushPending()
        fresh.edit { it.copy(description = "Saved update") }
        fresh.flushPending()
        assertEquals(1, repo.snapshot().tasks.size)
        val another = vm(SavedStateHandle(mapOf("boardId" to board))); loaded(another)
        assertEquals("", another.state.value.session!!.value.title)
    }

    @Test fun cleanCloseAndCleanProcessRecoveryReadLatestFormalValues() = runBlocking {
        val id = repo.create(NewTask("Original"))
        val editor = vm(SavedStateHandle(mapOf("taskId" to id))); loaded(editor)
        // Simulate a clean draft written by the previous app version or a lifecycle callback.
        draftStore.save(editor.state.value.session!!)
        repo.updateContent(id, TaskContent("Newer", "updated elsewhere", TextFormat.MARKDOWN, "", TextFormat.PLAIN, false))
        val fresh = vm(SavedStateHandle(mapOf("taskId" to id))); loaded(fresh)
        assertEquals("Newer", fresh.state.value.session!!.value.title)
        assertFalse(fresh.state.value.dirty)
        fresh.requestLeave(EditorAction.Close)
        val closed = async { fresh.events.first { it == TaskEditorEvent.Closed } }
        await { closed.isCompleted }
        assertNull(draftStore.load(fresh.state.value.session!!.sessionId))
    }

    @Test fun newerInvalidInputSurvivesAnOlderSaveResultAndClosing() = runBlocking {
        val id = repo.create(NewTask("Original"))
        val controlled = ControlledStore(RoomTaskStore(db)).apply { pause = true }
        val editor = vm(SavedStateHandle(mapOf("taskId" to id)), repository = TaskRepository(controlled, targets = targets)); loaded(editor)
        editor.edit { it.copy(title = "Submitted", dueDateInput = "2026-10-20", dueTimeInput = "") }
        await { controlled.started.isCompleted }
        editor.edit { it.copy(title = "", dueDateInput = "2026-", dueTimeInput = "not a time", description = "new input") }
        editor.requestLeave(EditorAction.Close)
        controlled.release.complete(Unit)
        val closed = async { editor.events.first { it == TaskEditorEvent.Closed } }
        await { closed.isCompleted }
        val draft = draftStore.load(editor.state.value.session!!.sessionId)!!
        assertEquals("", draft.value.title)
        assertEquals("2026-", draft.value.dueDateInput)
        assertEquals("not a time", draft.value.dueTimeInput)
        assertEquals("new input", draft.value.description)
        assertEquals("Submitted", draft.baseline!!.title)
        assertEquals("Submitted", repo.snapshot().tasks.getValue(id).title)
        assertEquals(1, controlled.writes)
    }
    @Test fun aNewTaskWhoseBoardWasDeletedIsCreatedOnTheBoardOfAllTasks() = runBlocking {
        val board = repo.createBoard("Deleted", TaskScopes.tags("status"))
        val editor = vm(SavedStateHandle(mapOf("boardId" to board))); loaded(editor)
        editor.edit { it.copy(title = "Keep after board deletion") }
        repo.deleteBoard(board)
        editor.requestLeave(EditorAction.Close)
        val closed = async { editor.events.first { it == TaskEditorEvent.Closed } }
        await { closed.isCompleted }
        assertNull(draftStore.load(editor.state.value.session!!.sessionId))
        assertEquals("Keep after board deletion", repo.snapshot().tasks.values.single().title)
        assertEquals(listOf(repo.snapshot().roles.globalBoardId), repo.snapshot().memberships.map { it.boardId })
    }

    @Test fun existingStartsReadingNewStartsEditingAndDoneOnlyReturnsToReadingAfterValidSave() = runBlocking {
        val id = repo.create(NewTask("Read by default", description = "# Heading"))
        val editor = vm(SavedStateHandle(mapOf("taskId" to id))); loaded(editor)
        assertFalse(editor.state.value.editing)
        val fresh = vm(); loaded(fresh); assertTrue(fresh.state.value.editing)
        editor.beginEditing(); assertTrue(editor.state.value.editing)
        editor.edit { it.copy(title = "", description = "**draft**") }
        editor.finishEditing()
        await { editor.state.value.saveStatus == EditorSaveStatus.INVALID }
        assertTrue(editor.state.value.editing)
        editor.edit { it.copy(title = "Saved", materials = "retained", materialsEnabled = false) }
        editor.finishEditing()
        await { !editor.state.value.editing }
        assertEquals("**draft**", repo.snapshot().tasks.getValue(id).description)
        assertEquals("retained", repo.snapshot().tasks.getValue(id).materials)
        assertFalse(repo.snapshot().tasks.getValue(id).materialsEnabled)
    }
    @Test fun explicitActionEmitsTypedFeedbackBeforeCloseWhileAutosaveDoesNot() = runBlocking {
        val id = repo.create(NewTask("Feedback"))
        val editor = vm(SavedStateHandle(mapOf("taskId" to id))); loaded(editor)
        val events = mutableListOf<TaskEditorEvent>()
        val collection = launch { editor.events.collect { events += it } }
        editor.beginEditing()
        editor.edit { it.copy(description = "Autosaved") }
        editor.flushPending()
        await { !editor.state.value.dirty }
        assertTrue(events.none { it is TaskEditorEvent.ActionSucceeded })
        editor.performTaskAction(TaskDetailAction.Copy)
        await { events.any { it == TaskEditorEvent.Closed } }
        val succeeded = events.filterIsInstance<TaskEditorEvent.ActionSucceeded>().single()
        assertEquals(TaskDetailAction.Copy, succeeded.action)
        assertEquals(id, succeeded.taskId)
        assertTrue(events.indexOf(succeeded) < events.indexOf(TaskEditorEvent.Closed))
        collection.cancelAndJoin()
    }

    @Test fun detailCompletionMembershipMoveAndTrashActionsUseRepositoryAndRefreshBaseline() = runBlocking {
        val id = repo.create(NewTask("Actions"))
        val editor = vm(SavedStateHandle(mapOf("taskId" to id))); loaded(editor)
        editor.performTaskAction(TaskDetailAction.Complete)
        await { !editor.state.value.busy && repo.snapshot().isCompleted(id) }
        editor.performTaskAction(TaskDetailAction.Reopen)
        await { !editor.state.value.busy && !repo.snapshot().isCompleted(id) }
        val board = repo.createBoard("Target", TaskScopes.tags("status"))
        editor.performTaskAction(TaskDetailAction.Membership(TaskBatchOperation.AddToBoard(board)))
        await { !editor.state.value.busy && BoardMembership(board, id) in repo.snapshot().memberships }
        editor.performTaskAction(TaskDetailAction.Move(TaskDrop(id, "global", TaskScopes.tags("status"), "tag:status-0", "tag:status-1")))
        await { !editor.state.value.busy && "status-1" in editor.state.value.session!!.value.tagIds }
        editor.performTaskAction(TaskDetailAction.Membership(TaskBatchOperation.RemoveFromBoard(board)))
        await { !editor.state.value.busy && BoardMembership(board, id) !in repo.snapshot().memberships }
        editor.performTaskAction(TaskDetailAction.Delete)
        val closed = async { editor.events.first { it == TaskEditorEvent.Closed } }; await { closed.isCompleted }
        val trash = vm(SavedStateHandle(mapOf("taskId" to id))); loaded(trash)
        assertTrue(trash.state.value.trashed); assertFalse(trash.state.value.editing)
        trash.performTaskAction(TaskDetailAction.Restore)
        await { !trash.state.value.busy && !trash.state.value.trashed }
        repo.delete(setOf(id))
        val destroyed = vm(SavedStateHandle(mapOf("taskId" to id))); loaded(destroyed)
        destroyed.performTaskAction(TaskDetailAction.PermanentlyDelete)
        val ended = async { destroyed.events.first { it == TaskEditorEvent.Closed } }; await { ended.isCompleted }
        assertFalse(id in repo.snapshot().tasks)
    }
    @Test fun copyingFromDetailPreservesHiddenMaterialsAndClosesOriginal() = runBlocking {
        val id = repo.create(NewTask("Copy source", materials = "hidden", materialsEnabled = false))
        val editor = vm(SavedStateHandle(mapOf("taskId" to id))); loaded(editor)
        editor.performTaskAction(TaskDetailAction.Copy)
        val closed = async { editor.events.first { it == TaskEditorEvent.Closed } }; await { closed.isCompleted }
        val copy = repo.snapshot().tasks.values.single { it.id != id }
        assertEquals("hidden", copy.materials); assertFalse(copy.materialsEnabled)
    }

    @Test fun finishEditingFailureAndConflictKeepEditingUntilSuccessfulRetryOrExplicitReload() = runBlocking {
        val id = repo.create(NewTask("Original"))
        val controlled = ControlledStore(RoomTaskStore(db)).apply { fail = true }
        val editor = vm(SavedStateHandle(mapOf("taskId" to id)), repository = TaskRepository(controlled, targets = targets)); loaded(editor)
        editor.edit { it.copy(description = "Keep editing") }; editor.finishEditing()
        await { editor.state.value.saveStatus == EditorSaveStatus.FAILED }
        assertTrue(editor.state.value.editing); assertFalse(editor.state.value.busy)
        controlled.fail = false; editor.finishEditing()
        await { !editor.state.value.editing }
        editor.edit { it.copy(title = "Mine") }
        repo.updateContent(id, TaskContent("Other", "Keep editing", TextFormat.MARKDOWN, "", TextFormat.PLAIN, false))
        editor.finishEditing()
        await { editor.state.value.conflicts.isNotEmpty() }
        assertTrue(editor.state.value.editing)
        assertEquals("Mine", editor.state.value.session!!.value.title)
        assertEquals("Other", repo.snapshot().tasks.getValue(id).title)
    }

    @Test fun remindersAddedOutOfOrderSaveCleanlyAndSurviveDraftRecovery() = runBlocking {
        val id = repo.create(NewTask("Reminded"))
        val handle = SavedStateHandle(mapOf("taskId" to id))
        val editor = vm(handle); loaded(editor)
        editor.beginEditing()
        editor.edit { it.withReminder(EditorReminder("late", 9_000, "Later")).withReminder(EditorReminder("early", 1_000)) }
        editor.edit { it.copy(dueReminderLeadMinutes = DueReminder.OFF) }
        editor.flushDraft()
        // The draft carries the new fields across a new process.
        val restored = vm(SavedStateHandle(mapOf("taskId" to id, "editor.sessionId" to handle.get<String>("editor.sessionId"))))
        loaded(restored)
        assertEquals(editor.state.value.session!!.value, restored.state.value.session!!.value)
        restored.abandon()
        // Saved in stored order, so the editor is clean afterwards and can leave editing.
        editor.finishEditing()
        await { !editor.state.value.editing }
        assertEquals(EditorSaveStatus.SAVED, editor.state.value.saveStatus)
        assertEquals(listOf("early", "late"), repo.snapshot().remindersFor(id).map { it.id })
        assertEquals(DueReminder.OFF, repo.snapshot().tasks.getValue(id).dueReminderLeadMinutes)
        editor.beginEditing()
        editor.edit { it.withReminder(EditorReminder("late", 9_000, "  ${"x".repeat(TaskReminder.MAX_MESSAGE_LENGTH + 1)}  ")) }
        editor.finishEditing()
        await { editor.state.value.saveStatus == EditorSaveStatus.INVALID }
        assertEquals("Later", repo.snapshot().reminders.getValue("late").message)
        editor.edit { it.withoutReminder("late") }
        editor.finishEditing()
        await { !editor.state.value.editing }
        assertEquals(listOf("early"), repo.snapshot().remindersFor(id).map { it.id })
    }

    /** Sync can give the board of all tasks the ID it has on the other device. */
    private suspend fun renameGlobalBoard(to: String) = RoomTaskStore(db).transaction { s ->
        val from = s.roles.globalBoardId
        fun id(board: String) = if (board == from) to else board
        s.copy(
            roles = s.roles.copy(globalBoardId = to), boards = s.boards.values.map { it.copy(id = id(it.id)) }.associateBy { it.id },
            configurations = s.configurations.map { it.copy(boardId = id(it.boardId)) }.toSet(), columns = s.columns.map { it.copy(boardId = id(it.boardId)) }.toSet(),
            memberships = s.memberships.map { it.copy(boardId = id(it.boardId)) }.toSet(), orders = s.orders.map { it.copy(boardId = id(it.boardId)) }.toSet(),
        ) to Unit
    }

    @Test fun aDraftOutlivesTheBoardAndTheTagsItWasMadeWith() = runBlocking {
        val editor = vm(SavedStateHandle(mapOf("boardId" to "global", "columnKey" to "tag:status-1"))); loaded(editor)
        editor.edit { it.copy(description = "No title yet", tagIds = setOf("status-1", "category-0")) }
        editor.requestLeave(EditorAction.Close)
        val closed = async { editor.events.first { it == TaskEditorEvent.Closed } }
        await { closed.isCompleted }
        val open = vm(SavedStateHandle(mapOf("boardId" to "global"))); loaded(open)
        open.edit { it.copy(title = "Still open") }
        renameGlobalBoard("other-global")
        repo.deleteTag("status-1"); repo.deleteTag("category-0")

        open.flushPending()
        assertEquals("Still open", repo.snapshot().tasks.values.single().title)
        val recovered = vm(SavedStateHandle(mapOf("boardId" to "other-global"))); loaded(recovered)
        assertEquals("No title yet", recovered.state.value.session!!.value.description)
        recovered.edit { it.copy(title = "Finished") }
        recovered.flushPending()
        val snapshot = repo.snapshot()
        val id = snapshot.tasks.values.single { it.title == "Finished" }.id
        assertEquals(listOf(snapshot.roles.defaultTagId), snapshot.tagsFor(id).map { it.id })
        assertEquals(listOf("other-global"), snapshot.memberships.filter { it.taskId == id }.map { it.boardId })
    }
}
