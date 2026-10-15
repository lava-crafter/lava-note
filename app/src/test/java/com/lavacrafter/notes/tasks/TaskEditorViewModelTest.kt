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
    private fun vm(handle: SavedStateHandle = SavedStateHandle(), store: TaskDraftStore = draftStore) =
        TaskEditorViewModel(repo, store, library, targets, handle, libraryTargetChoices(db.noteDao()), TargetPresentations(emptyList()))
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
            "prefillTargetKind" to ObjectKinds.NOTE, "prefillTargetId" to noteId.toString()))
        val first = vm(handle); loaded(first)
        val link = first.state.value.session!!.value.links.single()
        assertEquals(ObjectIdentity(ObjectKinds.NOTE, noteId.toString()), link.target)
        assertEquals(TaskLinkRoles.DESCRIPTION, link.role)
        assertTrue(repo.snapshot().tasks.isEmpty())
        first.edit { it.copy(title = "Created from note") }; first.flushDraft()
        val restored = vm(SavedStateHandle(mapOf("editor.sessionId" to handle.get<String>("editor.sessionId"))))
        loaded(restored)
        assertEquals(first.state.value.session, restored.state.value.session)
        restored.save()
        await { !restored.state.value.busy && restored.state.value.session!!.taskId != null }
        val id = restored.state.value.session!!.taskId!!
        val snapshot = repo.snapshot()
        assertEquals(setOf(snapshot.roles.globalBoardId, boardId), snapshot.memberships.filter { it.taskId == id }.map { it.boardId }.toSet())
        assertEquals(link.target, snapshot.references.single().target)
        repo.complete(id); assertTrue(repo.snapshot().isCompleted(id))
        repo.reopen(id); assertFalse(repo.snapshot().isCompleted(id))
        assertNotNull(db.noteDao().getNoteById(noteId))
    }
    @Test fun leavingAndOpeningLinksRequireChoiceAndStayDoesNotWrite() = runBlocking {
        val note = library.createNote("Note", null)
        val id = repo.create(NewTask("Task", links = listOf(TaskLinkInput(ObjectIdentity(ObjectKinds.NOTE, "$note"), TaskLinkRoles.MATERIAL))))
        val editor = vm(SavedStateHandle(mapOf("taskId" to id))); loaded(editor)
        editor.edit { it.copy(description = "Draft") }
        val link = editor.state.value.session!!.value.links.single()
        editor.requestLeave(EditorAction.OpenTarget(link))
        assertEquals(EditorAction.OpenTarget(link), editor.state.value.pendingAction)
        editor.resolveLeave(LeaveChoice.STAY)
        assertNull(editor.state.value.pendingAction)
        assertEquals("", repo.snapshot().tasks[id]!!.description)
        editor.requestLeave(EditorAction.Close)
        editor.resolveLeave(LeaveChoice.SAVE)
        await { repo.snapshot().tasks[id]!!.description == "Draft" && !editor.state.value.busy }
        assertNull(draftStore.load(editor.state.value.session!!.sessionId))
        assertFalse(editor.state.value.dirty)
    }
    @Test fun discardLeavesCreatedLibraryNoteAliveWithoutCreatingTask() = runBlocking {
        val editor = vm(); loaded(editor)
        editor.createLinkedNote("Independent", null, TaskLinkRoles.DESCRIPTION)
        await { editor.state.value.session!!.value.links.size == 1 && !editor.state.value.busy }
        val link = editor.state.value.session!!.value.links.single()
        val id = link.target.id.toLong()
        editor.requestLeave(EditorAction.Close)
        editor.resolveLeave(LeaveChoice.DISCARD)
        await { draftStore.load(editor.state.value.session!!.sessionId) == null }
        assertTrue(repo.snapshot().tasks.isEmpty())
        assertNotNull(db.noteDao().getNoteById(id))
        assertTrue(root.resolve("notes/$id").exists())
    }
    @Test fun conflictKeepsDraftBlocksLeavingAndExplicitReloadUsesLatest() = runBlocking {
        val id = repo.create(NewTask("Original"))
        val editor = vm(SavedStateHandle(mapOf("taskId" to id))); loaded(editor)
        editor.edit { it.copy(title = "Mine") }
        repo.updateContent(id, TaskContent("Other", "", TextFormat.PLAIN, "", TextFormat.PLAIN, false))
        editor.requestLeave(EditorAction.Close)
        editor.resolveLeave(LeaveChoice.SAVE)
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
            override suspend fun save(session: TaskEditorSession) = Unit
            override suspend fun clear(sessionId: String, throughRevision: Long) { cleared = true }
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
        editor.requestLeave(EditorAction.OpenTarget(EditorLink(target = ObjectIdentity(ObjectKinds.NOTE, "$note"), role = TaskLinkRoles.MATERIAL)))
        await { editor.state.value.error != null }
        assertEquals("Target is unavailable", editor.state.value.error)
    }
    @Test fun closingFailedRecoveryDoesNotEraseUnloadedDraft() = runBlocking {
        var cleared = false
        val broken = object : TaskDraftStore {
            override suspend fun load(sessionId: String): TaskEditorSession? = error("Unknown draft version")
            override suspend fun save(session: TaskEditorSession) = Unit
            override suspend fun clear(sessionId: String, throughRevision: Long) { cleared = true }
        }
        val editor = vm(store = broken)
        await { editor.state.value.error != null }
        editor.requestLeave(EditorAction.Close)
        val event = async { editor.events.first() }
        await { event.isCompleted }
        assertEquals(TaskEditorEvent.Closed, event.await())
        assertFalse(cleared)
    }
}
