// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.*
import com.lavacrafter.notes.R
import com.lavacrafter.notes.app.*
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.data.ColorFamily
import com.lavacrafter.notes.data.tasks.TaskTargetLifecycle
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.ui.adaptive.*
import com.lavacrafter.notes.ui.design.*
import com.lavacrafter.notes.workspace.*
import kotlinx.coroutines.runBlocking
import com.lavacrafter.notes.data.tasks.noteIdentity
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import java.util.UUID

/** Device integration coverage for the task sidebar registered by the real workspace/canvas route. */
class TaskSidebarDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val suffix = UUID.randomUUID().toString().take(8)
    private lateinit var container: AppContainer
    private lateinit var library: LibraryRepository
    private lateinit var workspace: WorkspaceViewModel
    private lateinit var nav: AppNavigator
    private var folder: Long? = null
    private val notes = mutableListOf<Long>()
    private val tasks = mutableListOf<String>()
    private var boardId: String? = null
    private var testWorkspaceId: WorkspaceId? = null
    private var previousWorkspaceId: WorkspaceId? = null
    private fun text(id: Int) = compose.activity.getString(id)

    @Before fun prepare() = runBlocking {
        val context = instrumentation.targetContext
        container = AppContainer(context)
        val database = AppDatabase.getDatabase(context)
        library = LibraryRepository(container.noteDao, NoteContentFileStore(context), container.appPreferences, database, TaskTargetLifecycle(database))
        folder = library.ensureRootFolder("Sidebar $suffix")
        val a = library.createNote("Sidebar A $suffix", folder)
        val b = library.createNote("Sidebar B $suffix", folder)
        notes += listOf(a, b)
        val linkA = requireNotNull(library.noteIdentity(a))
        val linkB = requireNotNull(library.noteIdentity(b))
        tasks += container.taskRepository.create(NewTask("Dual related $suffix", description = "description", materials = "materials", links = listOf(
            TaskLinkInput(linkA, TaskLinkRoles.DESCRIPTION), TaskLinkInput(linkA, TaskLinkRoles.MATERIAL))))
        tasks += container.taskRepository.create(NewTask("B related $suffix", links = listOf(TaskLinkInput(linkB, TaskLinkRoles.DESCRIPTION))))
        tasks += container.taskRepository.create(NewTask("Unrelated pending $suffix"))
        val completed = container.taskRepository.create(NewTask("Completed related $suffix", links = listOf(TaskLinkInput(linkA, TaskLinkRoles.DESCRIPTION))))
        tasks += completed
        container.taskRepository.complete(completed)
        boardId = container.taskRepository.createBoard("Sidebar board $suffix", TaskScopes.tags(container.taskRepository.snapshot().roles.statusGroupId))
        container.taskRepository.batch(setOf(tasks.first()), listOf(TaskBatchOperation.AddToBoard(boardId!!)))
        compose.runOnUiThread { workspace = ViewModelProvider(compose.activity, container.viewModelFactory)[WorkspaceViewModel::class.java] }
        compose.setContent {
            LavaTheme(lavaColorScheme(false, ColorFamily.ORANGE), lavaThemeProfile(UiShapeProfile.EXPRESSIVE)) {
                nav = rememberAppNavigator()
                val settings = androidx.compose.runtime.remember { ViewModelProvider(compose.activity, container.viewModelFactory)[SettingsViewModel::class.java] }
                AppNavHost(nav, calculateLavaWindowClass(compose.activity), settings, workspace, container, emptySet(), { _, _ -> }, {}, { _, _ -> })
            }
        }
        compose.waitUntil(15_000) { nav.current == AppKey.Home }
        compose.runOnIdle {
            previousWorkspaceId = workspace.managerState.value.activeWorkspaceId
            runBlocking { assertEquals(OpenNoteResult.Opened, workspace.openStandaloneNote(a)) }
            testWorkspaceId = workspace.state.value.workspaceId
            nav.open(AppKey.Workspace)
        }
        compose.waitUntil(15_000) { workspace.state.value.tabs.values.any { it.noteId == a } }
        compose.runOnIdle {
            val state = workspace.state.value
            runBlocking { workspace.splitPaneWithNote(state.focusedPaneId, SplitDirection.Right, b) }
        }
        compose.waitUntil(15_000) { workspace.state.value.tabs.values.any { it.noteId == b } }
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription(text(R.string.canvas_toggle_sidebar)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(text(R.string.canvas_toggle_sidebar)).performClick()
        compose.onNodeWithContentDescription(text(R.string.canvas_sidebar_tasks)).performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("task-sidebar:$b").fetchSemanticsNodes().isNotEmpty() }
    }

    /** The sidebar's list is lazy: in a phone's half-height sheet a row is not composed until it is scrolled to. */
    private fun inSidebar(noteId: Any, matcher: SemanticsMatcher): SemanticsNodeInteraction {
        compose.onNodeWithTag("task-sidebar:$noteId").performScrollToNode(matcher)
        return compose.onNode(matcher)
    }

    @Test fun taskSidebarTracksFocusedPaneAndSupportsFilteringAndLiveCompletion() {
        val a = notes[0]; val b = notes[1]
        compose.onNodeWithText("B related $suffix").assertExists()
        compose.onNodeWithText("Dual related $suffix").assertDoesNotExist()
        compose.runOnIdle { workspace.focusPane(workspace.state.value.panes.values.first { pane -> workspace.state.value.tabs[pane.activeTabId]?.noteId == a }.paneId) }
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Dual related $suffix").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Completed related $suffix").assertDoesNotExist()
        assertEquals(1, compose.onAllNodesWithTag("task-sidebar-card:${tasks.first()}").fetchSemanticsNodes().size)
        inSidebar(a, hasText(text(R.string.task_sidebar_remaining))).performClick()
        inSidebar(a, hasText("Unrelated pending $suffix")).assertIsDisplayed()
        compose.onNodeWithText("Completed related $suffix").assertDoesNotExist()
        compose.onNodeWithTag("task-sidebar-include-completed").assertDoesNotExist()
        inSidebar(a, hasText(text(R.string.task_sidebar_related))).performClick()
        inSidebar(a, hasTestTag("task-sidebar-include-completed")).performClick()
        inSidebar(a, hasText("Completed related $suffix")).assertIsDisplayed()
        inSidebar(a, hasTestTag("task-sidebar-toggle:${tasks.last()}")).performClick()
        compose.waitUntil(15_000) { runBlocking { container.taskRepository.snapshot().let { !it.isCompleted(tasks.last()) } } }
        // The button is off until the change is done, which the list learns of after the store.
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasTestTag("task-sidebar-toggle:${tasks.last()}") and isEnabled() and hasContentDescription(text(R.string.task_actions_complete)))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("task-sidebar-toggle:${tasks.last()}").performClick()
        compose.waitUntil(15_000) { runBlocking { container.taskRepository.snapshot().let { it.isCompleted(tasks.last()) } } }
        // Closing B via the workspace model must not leave B's sidebar entries registered.
        compose.runOnIdle {
            val state = workspace.state.value
            val pane = state.panes.values.first { p -> state.tabs[p.activeTabId]?.noteId == b }
            workspace.focusPane(pane.paneId)
            val tab = state.tabs.getValue(requireNotNull(pane.activeTabId))
            workspace.close(WorkspaceTabRef(state.workspaceId, pane.paneId, tab.tabId, b))
        }
        compose.waitUntil(15_000) { workspace.state.value.tabs.values.none { it.noteId == b } }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("task-sidebar:$a").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("B related $suffix").assertDoesNotExist()
    }

    @Test fun sidebarCreatePrefillsDescriptionAndUsesSharedEditorWithoutAddingPane() {
        val a = notes.first()
        compose.runOnIdle { workspace.focusPane(workspace.state.value.panes.values.first { workspace.state.value.tabs[it.activeTabId]?.noteId == a }.paneId) }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("task-sidebar:$a").fetchSemanticsNodes().isNotEmpty() }
        val paneCount = workspace.state.value.panes.size
        compose.onNodeWithTag("task-sidebar-new-in").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("lava-menu-item:board:$boardId").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("lava-menu-item:board:$boardId").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("task-editor-title").fetchSemanticsNodes().isNotEmpty() }
        val title = "Sidebar created $suffix"
        compose.onNodeWithTag("task-editor-title").performTextInput(title)
        compose.waitUntil(15_000) { runBlocking { container.taskRepository.snapshot().tasks.values.any { it.title == title } } }
        val created = runBlocking { container.taskRepository.snapshot().tasks.values.single { it.title == title }.id }
        tasks += created
        val snapshot = runBlocking { container.taskRepository.snapshot() }
        assertEquals(setOf(snapshot.roles.globalBoardId, boardId), snapshot.memberships.filter { it.taskId == created }.map { it.boardId }.toSet())
        assertTrue(snapshot.references.any { it.source == ObjectIdentity(ObjectKinds.TASK, created) && it.target == runBlocking { container.noteDao.noteIdentity(a) } && it.role == TaskLinkRoles.DESCRIPTION })
        assertEquals(paneCount, workspace.state.value.panes.size)
        compose.onNodeWithText(text(R.string.task_editor_close)).performScrollTo().performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("task-editor-title").fetchSemanticsNodes().isEmpty() }
        inSidebar(a, hasTestTag("task-sidebar-open:$created")).performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("task-detail-title").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("task-detail-title").assertTextContains(title)
        assertEquals(paneCount, workspace.state.value.panes.size)
    }

    @Test fun linkToAPermanentlyDeletedNoteShowsUnknownInsteadOfItsUuid() {
        val a = notes.first()
        val uuid = runBlocking {
            val gone = library.createNote("Sidebar gone $suffix", folder)
            val target = requireNotNull(library.noteIdentity(gone))
            tasks += container.taskRepository.create(NewTask("Lost link $suffix", materialsEnabled = true, links = listOf(
                TaskLinkInput(requireNotNull(library.noteIdentity(a)), TaskLinkRoles.DESCRIPTION), TaskLinkInput(target, TaskLinkRoles.MATERIAL))))
            library.deleteNote(requireNotNull(container.noteDao.getNoteById(gone)))
            library.permanentlyDeleteNote(gone)
            target.id
        }
        val task = tasks.last()
        compose.runOnIdle { workspace.focusPane(workspace.state.value.panes.values.first { workspace.state.value.tabs[it.activeTabId]?.noteId == a }.paneId) }
        compose.waitUntil(15_000) { runCatching { inSidebar(a, hasTestTag("task-sidebar-open:$task")) }.isSuccess }
        compose.onNodeWithTag("task-sidebar-open:$task").performClick()
        val label = listOf(R.string.reference_unknown_title, R.string.reference_kind_note, R.string.task_editor_missing).joinToString(" · ", transform = ::text)
        compose.waitUntil(15_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(label).performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText(uuid, substring = true).assertCountEquals(0)
    }

    @After fun cleanup() = runBlocking {
        if (::workspace.isInitialized) compose.runOnIdle {
            if (workspace.managerState.value.activeWorkspaceId == testWorkspaceId) workspace.closeWorkspace()
        }
        tasks.forEach { id -> runCatching { container.taskRepository.delete(setOf(id)); container.taskRepository.permanentlyDelete(setOf(id)) } }
        boardId?.let { container.taskRepository.deleteBoard(it) }
        folder?.let { runCatching { library.deleteFolderSubtree(it); library.permanentlyDeleteFolderSubtree(it) } }
        previousWorkspaceId?.let { previous -> compose.runOnIdle { workspace.activateWorkspace(previous) } }
        Unit // Nullable cleanup branches must not turn this JUnit @After method into Unit?.
    }
}
