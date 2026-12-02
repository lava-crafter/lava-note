// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.data.tasks.*
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.editor.*
import com.lavacrafter.notes.tasks.editor.ui.*
import com.lavacrafter.notes.ui.adaptive.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.util.UUID

class TaskPhase5DeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private lateinit var db: AppDatabase
    private lateinit var repo: TaskRepository
    private lateinit var editor: TaskEditorViewModel
    private lateinit var library: LibraryRepository
    private lateinit var targets: TargetResolvers
    private lateinit var root: File
    private val stores = mutableListOf<ViewModelStore>()
    private var closed by mutableStateOf(false)
    @Before fun before() {
        com.lavacrafter.notes.prepareUiPhase2Orientation()
        com.lavacrafter.notes.assertUiPhase2Orientation()
        compose.runOnUiThread { compose.activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        root = File(context.noBackupFilesDir, "ui-phase5-${UUID.randomUUID()}")
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).addCallback(object : androidx.room.RoomDatabase.Callback() {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) { TaskSchema.initialize(db) }
        }).build()
        targets = libraryTargetResolvers(db.noteDao())
        repo = TaskRepository(RoomTaskStore(db), targets = targets)
        library = LibraryRepository(db.noteDao(), NoteContentFileStore(context, File(root, "notes")), AppPreferences(context), db, TaskTargetLifecycle(db))
    }
    @After fun after() = runBlocking {
        withContext(Dispatchers.Main) { stores.forEach { it.clear() } }
        db.close(); root.deleteRecursively(); Unit
    }
    private suspend fun model(taskId: String? = null) {
        withContext(Dispatchers.Main) {
            val store = ViewModelStore().also { stores += it }
            editor = TaskEditorViewModel(repo, FileTaskDraftStore(File(root, "drafts")), library, targets,
                SavedStateHandle(mapOf("taskId" to taskId)), libraryTargetChoices(db.noteDao()), TargetPresentations(emptyList()))
            store.put("editor", editor)
        }
        withTimeout(10_000) { editor.state.first { !it.loading } }
        assertNull(editor.state.value.error)
    }
    private fun show() {
        compose.setContent { MaterialTheme { if (!closed) TaskEditorRoute(editor, LavaWindowClass.Compact, { closed = true }, {}, {}) } }
    }
    private fun capture(name: String) {
        val directory = File(context.getExternalFilesDir(null), "ui-phase5").apply { mkdirs() }
        check(androidx.test.uiautomator.UiDevice.getInstance(instrumentation).takeScreenshot(File(directory, "$name.png")))
    }
    @Test fun readingEditingMaterialsRadiosMarkdownAndDoneUseActualAutosave() = runBlocking {
        val id = repo.create(NewTask("Read first", description = "# Rendered title\n\n**body**", materials = "retained hidden", materialsEnabled = false))
        model(id); show()
        compose.onNodeWithText("Rendered title").assertIsDisplayed()
        compose.onNodeWithTag("task-editor-description").assertDoesNotExist()
        compose.onNodeWithTag("task-detail-materials").assertDoesNotExist()
        compose.onNodeWithTag("task-editor-edit").performClick()
        compose.onNodeWithTag("task-editor-materials-toggle").performScrollTo().performClick()
        compose.onNodeWithTag("task-editor-materials").assertTextContains("retained hidden")
        compose.onNodeWithTag("task-editor-materials-toggle").performScrollTo().performClick()
        compose.onNodeWithTag("task-editor-materials").assertDoesNotExist()
        compose.onNodeWithTag("task-editor-radio:status-1").performScrollTo().performClick()
        compose.onNodeWithTag("task-editor-radio:status-1").assertIsSelected()
        compose.onNodeWithTag("task-editor-checkbox:category-1").performScrollTo().performClick()
        compose.onNodeWithTag("task-editor-checkbox:category-1").assertIsOn()
        compose.onNodeWithTag("task-editor-description").performScrollTo().performTextReplacement("# New heading\n\n**new body**")
        compose.onNodeWithTag("task-editor-done").performScrollTo().performClick()
        compose.waitUntil(15_000) { !editor.state.value.editing }
        compose.onNodeWithText("New heading").assertIsDisplayed()
        val task = repo.snapshot().tasks.getValue(id)
        assertEquals("retained hidden", task.materials); assertFalse(task.materialsEnabled)
        assertTrue(repo.snapshot().isCompleted(id).not())
        capture("reading")
    }
    @Test fun invalidDoneStaysEditingCalendarAndClockCommitLocalDateAndTime() = runBlocking {
        model(); show()
        compose.onNodeWithTag("task-editor-done").performClick()
        compose.waitUntil(10_000) { editor.state.value.saveStatus == EditorSaveStatus.INVALID }
        assertTrue(editor.state.value.editing)
        compose.onNodeWithTag("task-editor-title").performTextInput("Date task")
        compose.onNodeWithTag("task-editor-date").performScrollTo().performTextInput("20261020")
        compose.onNodeWithTag("task-editor-date").assertTextContains("2026-10-20")
        compose.onNodeWithTag("task-editor-calendar").performScrollTo().performClick()
        compose.onNodeWithTag("task-date-picker").assertIsDisplayed()
        capture("calendar")
        compose.onNodeWithTag("task-date-confirm").performClick()
        compose.onNodeWithTag("task-editor-clock").performScrollTo().performClick()
        compose.onNodeWithTag("task-time-picker").assertIsDisplayed()
        capture("clock")
        compose.onNodeWithText(compose.activity.getString(R.string.common_confirm)).performClick()
        compose.onNodeWithTag("task-editor-done").performScrollTo().performClick()
        compose.waitUntil(15_000) { !editor.state.value.editing }
        val task = repo.snapshot().tasks.values.single()
        assertEquals("2026-10-20", repo.time.dateOf(task.dueAtUtcMillis!!).toString())
        assertFalse(task.dueDateOnly)
        assertEquals("09:00", java.time.Instant.ofEpochMilli(task.dueAtUtcMillis!!).atZone(repo.time.zone()).toLocalTime().toString())
    }
    @Test fun readActionsCompleteReopenMoveMembershipCopyDeleteRestoreAndPermanentDeleteAreReachable() = runBlocking {
        val id = repo.create(NewTask("Actions")); val board = repo.createBoard("Extra board", TaskScopes.tags("status"))
        model(id); show()
        compose.onNodeWithTag("task-detail-complete").performScrollTo().performClick()
        compose.waitUntil(15_000) { !editor.state.value.busy && runBlocking { repo.snapshot().isCompleted(id) } }
        compose.onNodeWithTag("task-detail-complete").performScrollTo().performClick()
        compose.waitUntil(15_000) { !editor.state.value.busy && runBlocking { !repo.snapshot().isCompleted(id) } }
        compose.onNodeWithTag("task-detail-more").performScrollTo().performClick()
        compose.onNodeWithTag("lava-menu-item:task-boards").performClick()
        compose.onNodeWithTag("membership-mode-add").performScrollTo().performClick()
        compose.onNodeWithTag("membership-target-$board").performScrollTo().performClick()
        compose.onNode(hasText(compose.activity.getString(R.string.task_editor_add_board)) and hasClickAction()).performClick()
        compose.waitUntil(15_000) { !editor.state.value.busy && runBlocking { BoardMembership(board, id) in repo.snapshot().memberships } }
        androidx.test.uiautomator.UiDevice.getInstance(instrumentation).pressBack()
        compose.onNodeWithTag("task-detail-more").performScrollTo().performClick()
        compose.onNodeWithTag("lava-menu-item:task-move").performClick()
        compose.onNodeWithText(repo.snapshot().tags.getValue("status-1").name).performScrollTo().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.task_browser_set)).performClick()
        compose.waitUntil(15_000) { !editor.state.value.busy && "status-1" in editor.state.value.session!!.value.tagIds }
        compose.onNodeWithTag("task-detail-more").performScrollTo().performClick()
        compose.onNodeWithTag("lava-menu-item:task-copy").assertIsDisplayed()
        compose.onNodeWithTag("lava-menu-item:task-delete").performClick()
        compose.waitUntil(15_000) { closed }
        assertNotNull(repo.snapshot().tasks.getValue(id).deletedAtUtcMillis)
        // Reopen through the same shared route, now with the trashed task identity.
        model(id)
        compose.runOnIdle { closed = false }
        compose.onNodeWithTag("task-detail-restore").performScrollTo().performClick()
        compose.waitUntil(15_000) { !editor.state.value.busy && !editor.state.value.trashed }
        compose.onNodeWithTag("task-detail-more").performScrollTo().performClick()
        compose.onNodeWithTag("lava-menu-item:task-copy").performClick()
        compose.waitUntil(15_000) { closed }
        assertEquals(2, repo.snapshot().tasks.size)
        repo.delete(setOf(id)); model(id); compose.runOnIdle { closed = false }
        compose.onNodeWithTag("task-detail-permanent-delete").performScrollTo().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.common_confirm)).performClick()
        compose.waitUntil(15_000) { closed }
        assertFalse(id in repo.snapshot().tasks)
    }
    @Test fun wideScrimClosesAfterSaveAndBlocksUnderlyingClicks() = runBlocking {
        val id = repo.create(NewTask("Overlay")); model(id)
        var underlying = 0
        compose.setContent {
            // Fit the real modal into an expanded logical viewport on this physical phone.
            CompositionLocalProvider(LocalDensity provides Density(.9f, 1f)) {
                MaterialTheme {
                    Box(Modifier.fillMaxSize().clickable { underlying++ })
                    if (!closed) TaskDetailHost(LavaWindowClass(LavaWindowWidthClass.EXPANDED), { editor.requestLeave(EditorAction.Close) }) {
                        TaskEditorRoute(editor, LavaWindowClass.Compact, { closed = true }, {}, {})
                    }
                }
            }
        }
        compose.onNodeWithTag("task-editor-edit").performClick()
        compose.onNodeWithTag("task-editor-title").performTextReplacement("Saved by scrim")
        capture("wide-overlay")
        compose.onNodeWithTag("task-detail-scrim").performTouchInput { click(androidx.compose.ui.geometry.Offset(10f, center.y)) }
        compose.waitUntil(15_000) { closed }
        assertEquals(0, underlying)
        assertEquals("Saved by scrim", repo.snapshot().tasks.getValue(id).title)
    }
}
