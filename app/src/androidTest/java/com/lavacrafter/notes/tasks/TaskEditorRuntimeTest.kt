// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.data.tasks.*
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.markdown.*
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.editor.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.Clock
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class TaskEditorRuntimeTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: AppDatabase
    private lateinit var repo: TaskRepository
    private lateinit var library: LibraryRepository
    private lateinit var root: File
    private lateinit var targets: TargetResolvers
    private val stores = mutableListOf<ViewModelStore>()
    @Before fun before() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).addCallback(object : androidx.room.RoomDatabase.Callback() {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) { TaskSchema.initialize(db) }
        }).build()
        root = File(context.noBackupFilesDir, "phase3-test-${UUID.randomUUID()}")
        targets = libraryTargetResolvers(db.noteDao())
        repo = TaskRepository(RoomTaskStore(db), targets = targets)
        library = LibraryRepository(db.noteDao(), NoteContentFileStore(context, File(root, "notes")), AppPreferences(context), db, TaskTargetLifecycle(db))
    }
    @After fun after() = runBlocking {
        withContext(Dispatchers.Main) { stores.forEach { it.clear() } }
        db.close(); root.deleteRecursively(); Unit
    }
    private suspend fun editor(handle: SavedStateHandle): TaskEditorViewModel = withContext(Dispatchers.Main) {
        val store = ViewModelStore().also { stores += it }
        TaskEditorViewModel(repo, FileTaskDraftStore(File(root, "drafts")), library, targets, handle,
            libraryTargetChoices(db.noteDao()), TargetPresentations(emptyList())).also { store.put("editor", it) }
    }
    private suspend fun loaded(editor: TaskEditorViewModel) {
        withTimeout(10_000) { editor.state.first { !it.loading } }
        assertNull(editor.state.value.error)
    }
    @Test fun independentEditorAndStoreRecreationRecoverLongRawDraftWithoutFormalCommit() = runBlocking {
        val task = repo.create(NewTask("Original"))
        val handle = SavedStateHandle(mapOf("taskId" to task))
        val first = editor(handle); loaded(first)
        val source = "# Long source 📝\n".repeat(10_000)
        withContext(Dispatchers.Main) {
            first.edit { it.copy(description = source, descriptionFormat = TextFormat.MARKDOWN,
                dueDateInput = "2026-", dueTimeInput = "invalid") }
            first.flushDraft()
            stores.first().clear()
        }
        val freshHandle = SavedStateHandle(mapOf("taskId" to task, "editor.sessionId" to handle.get<String>("editor.sessionId")))
        val recreated = editor(freshHandle); loaded(recreated)
        assertEquals(source, recreated.state.value.session!!.value.description)
        assertEquals("2026-", recreated.state.value.session!!.value.dueDateInput)
        assertEquals("invalid", recreated.state.value.session!!.value.dueTimeInput)
        assertEquals(TextFormat.MARKDOWN, recreated.state.value.session!!.value.descriptionFormat)
        assertEquals("", repo.snapshot().tasks.getValue(task).description)
        assertTrue(recreated.state.value.dirty)
    }
    @Test fun libraryNoteSurvivesClosingUncreatedTaskDraft() = runBlocking {
        val editor = editor(SavedStateHandle()); loaded(editor)
        withContext(Dispatchers.Main) { editor.createLinkedNote("Independent note", null, TaskLinkRoles.DESCRIPTION) }
        val linked = withTimeout(10_000) { editor.state.first { !it.busy && it.session?.value?.links?.size == 1 } }
        val noteId = linked.session!!.value.links.single().target.id.toLong()
        withContext(Dispatchers.Main) {
            editor.requestLeave(EditorAction.Close)
        }
        withTimeout(10_000) { editor.events.first { it == TaskEditorEvent.Closed } }
        assertNotNull(db.noteDao().getNoteById(noteId))
        assertTrue(File(root, "notes/$noteId").exists())
        assertTrue(repo.snapshot().tasks.isEmpty())
    }
    @Test fun actualRuntimeParsesSafeMarkdownAndDateOnlyInput() = runBlocking {
        val time = TaskTime(Clock.systemUTC()) { ZoneId.of("America/New_York") }
        val date = LocalDate.of(2026, 3, 8)
        val utc = time.input(date)
        assertEquals(LocalTime.of(23, 59), java.time.Instant.ofEpochMilli(utc).atZone(time.zone()).toLocalTime())
        val doc = MarkdownEngine.parse("# Heading\n\n- [x] Done\n\n[safe](https://example.com) [unsafe](javascript:alert(1)) ![alt](https://remote.invalid/image)")
        assertTrue(doc.blocks.first() is MarkdownBlock.Heading)
        val list = doc.blocks.filterIsInstance<MarkdownBlock.ListBlock>().single()
        assertEquals(true, list.items.single().checked)
        val spans = doc.blocks.filterIsInstance<MarkdownBlock.Paragraph>().flatMap { it.content }
        assertTrue(spans.any { it.url == "https://example.com" })
        assertFalse(spans.any { it.url?.startsWith("javascript:") == true })
        assertTrue(spans.any { it.text == "alt" && it.url == null })
    }
}
