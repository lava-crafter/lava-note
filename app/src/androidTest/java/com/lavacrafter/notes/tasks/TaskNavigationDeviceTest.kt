// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import android.graphics.Bitmap
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsViewModel
import com.lavacrafter.notes.LibraryViewModel
import com.lavacrafter.notes.app.*
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.data.ColorFamily
import com.lavacrafter.notes.data.tasks.TaskTargetLifecycle
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.ui.adaptive.*
import com.lavacrafter.notes.ui.design.*
import com.lavacrafter.notes.workspace.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.util.UUID

/** Exercises the actual app nav graph, factory, shared editor and library/workspace adapters. */
class TaskNavigationDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val testName = org.junit.rules.TestName()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val args get() = InstrumentationRegistry.getArguments()
    private lateinit var container: AppContainer
    private lateinit var library: LibraryRepository
    private lateinit var nav: AppNavigator
    private val entryOwners = mutableMapOf<AppKey, androidx.lifecycle.ViewModelStoreOwner>()
    private lateinit var workspace: WorkspaceViewModel
    private var taskId: String? = null
    private var folderId: Long? = null
    private var noteId: Long? = null
    private val integrationNoteIds = mutableSetOf<Long>()
    private val integrationBoards = mutableListOf<String>()
    private var previousViews: TaskViewPreferences? = null
    private var previousScope: String? = null
    private val suffix = UUID.randomUUID().toString().take(8)
    private fun text(id: Int) = compose.activity.getString(id)
    private val compact get() = args.getString("taskWindow") == "compact"

    @Before fun prepare() = runBlocking {
        com.lavacrafter.notes.prepareUiPhase2Orientation()
        com.lavacrafter.notes.assertUiPhase2Orientation()
        val context = instrumentation.targetContext
        container = AppContainer(context)
        previousViews = container.taskViewPreferences.values.first()
        previousScope = container.taskRepository.snapshot().boards.getValue("global").activeScope
        val database = AppDatabase.getDatabase(context)
        library = LibraryRepository(container.noteDao, NoteContentFileStore(context), container.appPreferences, database, TaskTargetLifecycle(database))
        folderId = library.ensureRootFolder("Phase4 folder $suffix")
        noteId = library.createNote("Phase4 note $suffix", folderId)
        taskId = container.taskRepository.create(NewTask("Phase4 task $suffix", description = "Context preservation", tagIds = setOf("category-1"), materialsEnabled = true, links = listOf(
            TaskLinkInput(requireNotNull(library.noteIdentity(noteId!!)), TaskLinkRoles.DESCRIPTION),
            TaskLinkInput(ObjectIdentity(ObjectKinds.FOLDER, requireNotNull(container.noteDao.getFolderById(folderId!!)).uuid), TaskLinkRoles.MATERIAL))))
        container.taskViewPreferences.selectBoard("global")
        container.taskViewPreferences.setView("global", TaskViewPreference())
        container.taskRepository.classifyBoard("global", TaskScopes.tags("status"))
        compose.runOnUiThread {
            val provider = ViewModelProvider(compose.activity, container.viewModelFactory)
            workspace = provider[WorkspaceViewModel::class.java]
        }
        compose.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, args.getString("taskFontScale")?.toFloat() ?: baseDensity.fontScale),
            ) {
                LavaTheme(lavaColorScheme(args.getString("taskTheme") == "dark", ColorFamily.ORANGE), lavaThemeProfile(UiShapeProfile.EXPRESSIVE)) {
                    nav = rememberAppNavigator()
                    val settings = remember { ViewModelProvider(compose.activity, container.viewModelFactory)[SettingsViewModel::class.java] }
                    val window = if (compact) LavaWindowClass.Compact else calculateLavaWindowClass(compose.activity)
                    androidx.compose.material3.Surface(if (compact) Modifier.width(390.dp).fillMaxHeight() else Modifier.fillMaxSize()) {
                        AppNavigationChrome(nav, window) {
                            AppNavHost(nav, window, settings, workspace, container, emptySet(), { _, _ -> }, {}, { _, _ -> },
                                entryOwners = entryOwners)
                        }
                    }
                }
            }
        }
    }

    private fun tasks(): TasksViewModel = ViewModelProvider(entryOwners.getValue(AppKey.Tasks), container.viewModelFactory)[TasksViewModel::class.java]
    private fun waitForDestination(done: (AppKey) -> Boolean) { compose.waitUntil(15_000) { done(nav.current) }; compose.waitForIdle() }
    private fun waitForDestination(key: AppKey) = waitForDestination { it == key }
    private fun assertSystemBarsVisible(visible: Boolean) {
        compose.waitUntil(10_000) {
            val insets = androidx.core.view.ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
            insets != null && insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.statusBars()) == visible &&
                insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.navigationBars()) == visible
        }
    }
    private fun enterTasks(): TasksViewModel {
        // The bottom bar in compact mode, the rail otherwise.
        compose.onNodeWithTag(AutomationTags.appNavTasks).performClick()
        waitForDestination(AppKey.Tasks)
        lateinit var vm: TasksViewModel
        compose.runOnIdle { vm = tasks() }
        compose.waitUntil(15_000) { !vm.state.value.loading }
        assertSystemBarsVisible(true)
        compose.runOnIdle {
            vm.setSearch(suffix)
            vm.setRequiredTags(setOf("category-1"))
            vm.setCompleted(false)
            vm.setHighlight(DateHighlight.Today)
        }
        capture("browser")
        compose.onNodeWithTag("task-card-$taskId").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("task-detail-title").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("task-editor-edit").performClick()
        // Link resolution is asynchronous and may finish after the form's initial snapshot.
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text(R.string.task_editor_open)).fetchSemanticsNodes().size == 2 }
        assertSystemBarsVisible(true)
        return vm
    }

    @Test fun noteOpenAndEmptyWorkspaceReturnPreserveEditorSearchFiltersAndEntry() {
        val vm = enterTasks()
        val before = vm.state.value.session
        compose.onNodeWithTag("task-editor-title").performTextReplacement("Unsaved $suffix")
        compose.onAllNodesWithText(text(R.string.task_editor_open)).onFirst().performScrollTo().performClick()
        waitForDestination(AppKey.Workspace)
        assertSystemBarsVisible(false)
        assertTrue(workspace.managerState.value.workspaces.values.flatMap { it.tabs.values }.any { it.noteId == noteId })
        compose.runOnIdle {
            val state = workspace.state.value
            val pane = state.panes.values.first { it.tabIds.isNotEmpty() }
            val tab = state.tabs.getValue(pane.tabIds.first())
            workspace.close(WorkspaceTabRef(state.workspaceId, pane.paneId, tab.tabId, tab.noteId))
        }
        waitForDestination(AppKey.Tasks)
        assertSystemBarsVisible(true)
        // The same Tasks screen, not a new one: its view model is still the one from before.
        compose.runOnIdle { assertSame(vm, tasks()) }
        assertEquals(before, vm.state.value.session)
        compose.onNodeWithTag("task-editor-title").assertTextContains("Unsaved $suffix")
        assertEquals("Unsaved $suffix", runBlocking { container.taskRepository.snapshot().tasks.getValue(taskId!!).title })
        capture("note-return")
    }

    @Test fun leavingTasksWithAnOpenEditorClosesItThroughItsLeavePath() {
        val vm = enterTasks()
        compose.onNodeWithTag("task-editor-title").performTextReplacement("Left for recent $suffix")
        compose.onNodeWithTag(AutomationTags.appNavRecent).performClick()
        // The editor closes and saves first; only then does recent show.
        compose.waitUntil(15_000) { nav.currentTab == TopLevel.Recent }
        assertEquals(null, vm.state.value.session.editor)
        assertEquals("Left for recent $suffix", runBlocking { container.taskRepository.snapshot().tasks.getValue(taskId!!).title })
        compose.onNodeWithTag(AutomationTags.appNavTasks).performClick()
        waitForDestination(AppKey.Tasks)
        compose.runOnIdle { assertSame(vm, tasks()) }
        compose.onNodeWithTag("task-card-$taskId").assertExists()
        compose.onAllNodesWithTag("task-editor-title").assertCountEquals(0)
        capture("leave-with-editor")
    }

    @Test fun folderOpenUsesInitialSelectionAndBackReturnsToSameTaskDetail() {
        val vm = enterTasks()
        val before = vm.state.value.session
        compose.onAllNodesWithText(text(R.string.task_editor_open)).onLast().performScrollTo().performClick()
        waitForDestination { it is AppKey.TaskFolder }
        assertSystemBarsVisible(true)
        lateinit var libraryVm: LibraryViewModel
        compose.runOnIdle { libraryVm = ViewModelProvider(entryOwners.getValue(nav.current), container.viewModelFactory)[LibraryViewModel::class.java] }
        compose.waitUntil(15_000) { libraryVm.selectedFolderId.value == folderId }
        capture("folder-open")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        waitForDestination(AppKey.Tasks)
        assertSystemBarsVisible(true)
        assertEquals(before, vm.state.value.session)
        compose.onNodeWithTag("task-editor-title").assertTextContains("Phase4 task $suffix")
    }

    @Test fun completeDetailReachableWithActualKeyboardAndVisualCapture() {
        enterTasks()
        compose.onNodeWithTag("task-editor-title").performClick()
        compose.runOnUiThread {
            compose.activity.window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            compose.activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                .showSoftInput(compose.activity.currentFocus, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
        compose.waitUntil(10_000) {
            androidx.core.view.ViewCompat.getRootWindowInsets(compose.activity.window.decorView)?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
        }
        capture("keyboard-title")
        compose.onNodeWithTag("task-editor-create-material").performScrollTo().assertIsDisplayed()
        capture("keyboard-materials")
        compose.onNodeWithTag("task-editor-time").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("task-editor-save-status").performScrollTo().assertIsDisplayed()
    }

    @Test fun taskBrowserAndDetailKeepTheSystemBarsLikeTheOtherTopLevelScreens() {
        assertSystemBarsVisible(true)
        val vm = enterTasks()
        compose.onNodeWithText(text(R.string.task_editor_close)).performClick()
        compose.waitUntil(15_000) { vm.state.value.session.editor == null }
        assertSystemBarsVisible(true)
        capture("browser-system-bars-shown")
        compose.onNodeWithTag("task-back").performClick()
        waitForDestination(AppKey.Home)
        assertSystemBarsVisible(true)
    }

    @Test fun deepNoteTabsPagesAndScrollbarWorkThroughActualWorkspace() = runBlocking {
        val child = container.noteDao.insertFolder(FolderEntity(name = "Level two $suffix", parentId = folderId))
        val deep = container.noteDao.insertFolder(FolderEntity(name = "Level three $suffix", parentId = child))
        val other = library.createNote("Other $suffix", folderId)
        val target = library.createNote("Deep $suffix", deep)
        integrationNoteIds += listOf(other, target)
        container.noteDao.updateNote(requireNotNull(container.noteDao.getNoteById(target)).copy(canvasWidth = 794f, canvasHeight = 1123f, canvasPageHeight = 1123f))
        container.noteContentRepository.loadPageContents(target)
        val pages = (0 until 200).map { PageContentData(pageId = 10000L + it, pageIndex = it) }
        container.noteContentRepository.savePageContents(target, pages)
        assertEquals(200, container.noteContentRepository.loadNote(target).pageContents.size)
        enterTasks()
        compose.onAllNodesWithText(text(R.string.task_editor_open)).onFirst().performScrollTo().performClick()
        waitForDestination(AppKey.Workspace)
        withContext(Dispatchers.Main) { workspace.openStandaloneNote(other) }
        compose.waitUntil(15000) { compose.onAllNodesWithTag("workspace-action-collapse-tabs").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("workspace-action-collapse-tabs").performClick()
        compose.onNodeWithTag("workspace-action-expand-tabs").assertIsDisplayed().performClick()
        compose.onNodeWithTag("workspace-action-collapse-tabs").assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.canvas_toggle_sidebar)).performClick()
        // The sidebar opens on Pages.
        compose.onNodeWithText(text(R.string.canvas_sidebar_notes)).performClick()
        compose.onNodeWithTag("note-browser-search").performTextInput("Deep $suffix")
        compose.onNodeWithTag("note-browser-search").performImeAction()
        compose.onNodeWithTag("note-browser-search:$target").performScrollTo().performClick()
        compose.waitUntil(15000) { workspace.state.value.let { ws -> ws.panes[ws.focusedPaneId]?.activeTabId?.let { ws.tabs[it]?.noteId } == target } }
        compose.waitForIdle()
        // Opening a note closes the sidebar. The sidebar button closes it too: in a narrow window it
        // is a bottom sheet, which a touch at a fixed place on the screen may land on.
        fun sidebarGone() = compose.waitUntil(15000) { compose.onAllNodesWithTag("canvas-sidebar").fetchSemanticsNodes().isEmpty() }
        fun closeSidebar() { compose.onNodeWithContentDescription(text(R.string.canvas_toggle_sidebar)).performClick(); sidebarGone() }
        sidebarGone()
        compose.onNodeWithContentDescription(text(R.string.canvas_toggle_sidebar)).performClick()
        compose.onNodeWithText(text(R.string.canvas_sidebar_pages)).performClick()
        compose.waitUntil(15000) { compose.onAllNodesWithTag("pages-scrollbar").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("pages-list").performScrollToIndex(101)
        compose.onNodeWithTag("page-thumbnail:10100").performClick()
        // Choosing a page moves the canvas there and leaves the sidebar open.
        compose.waitUntil(15000) { compose.onAllNodes(hasTestTag("page-thumbnail:10100") and isSelected()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("pages-list").assertIsDisplayed()
        closeSidebar()
        compose.onNodeWithContentDescription(text(R.string.canvas_toggle_sidebar)).performClick()
        compose.waitUntil(15000) { compose.onAllNodes(hasTestTag("page-thumbnail:10100") and isSelected()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("page-thumbnail:10100").assertIsDisplayed().assertIsSelected()
        val list = compose.onNodeWithTag("pages-list").fetchSemanticsNode().boundsInRoot
        val current = compose.onNodeWithTag("page-thumbnail:10100").fetchSemanticsNode().boundsInRoot
        assertTrue(kotlin.math.abs(current.center.y - list.center.y) < current.height / 2)
        compose.onNodeWithTag("pages-scrollbar").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(.85f) }
        compose.onNodeWithTag("page-thumbnail:10100").assertDoesNotExist()
        closeSidebar()
        compose.onNodeWithContentDescription(text(R.string.canvas_toggle_sidebar)).performClick()
        compose.onNodeWithTag("page-thumbnail:10100").assertIsDisplayed().assertIsSelected()
        assertEquals(200, container.noteContentRepository.loadPageContents(target).size)
        capture("phase9-deep-note-current-page")
        Unit
    }

    @Test fun newBoardTaskDragCancelTransferAndBatchKeepOneIdentity() = runBlocking {
        val vm = enterTasks()
        compose.onNodeWithTag("task-editor-done").performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.task_editor_close)).performClick()
        compose.waitUntil(15000) { vm.state.value.session.editor == null }
        fun createBoard(name: String) {
            compose.onNodeWithTag("task-board-name").performTextInput(name)
            compose.onNode(hasText(text(R.string.task_board_create)) and hasClickAction() and
                hasAnyAncestor(hasTestTag("task-create-board-dialog"))).performClick()
            compose.waitUntil(15000) { vm.state.value.snapshot?.boards?.values?.any { it.name == name } == true }
            integrationBoards += vm.state.value.snapshot!!.boards.values.single { it.name == name }.id
        }
        compose.onNodeWithTag("task-board-menu").performClick()
        compose.onNodeWithTag("lava-menu-item:new-board").performClick()
        createBoard("Phase9 source $suffix")
        // The new board is selected before createBoard ends, and the button stays disabled until then.
        compose.waitUntil(15000) { vm.state.value.session.boardId == integrationBoards.first() &&
            compose.onAllNodes(hasTestTag("task-new") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("task-new").performClick()
        compose.waitUntil(15000) { compose.onAllNodesWithTag("task-editor-title").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("task-editor-title").performTextInput("Phase9 new $suffix")
        compose.onNodeWithTag("task-editor-description").performScrollTo().performTextInput("# Integrated $suffix")
        compose.onNodeWithTag("task-editor-date").performScrollTo().performTextInput("20261030")
        compose.onNodeWithTag("task-editor-radio:status-1").performScrollTo().performClick()
        compose.onNodeWithTag("task-editor-done").performScrollTo().performClick()
        compose.waitUntil(15000) { compose.onAllNodesWithTag("task-detail-title").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Integrated $suffix").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.task_editor_close)).performClick()
        compose.waitUntil(15000) { vm.state.value.session.editor == null }
        val id = container.taskRepository.snapshot().tasks.values.single { it.title == "Phase9 new $suffix" }.id
        compose.onNodeWithTag("task-columns").performScrollToIndex(1)
        val beforeCancel = container.taskRepository.snapshot()
        val row = compose.onNodeWithTag("task-columns").fetchSemanticsNode().boundsInRoot
        val source = compose.onNodeWithTag("task-card-$id").fetchSemanticsNode().boundsInRoot
        compose.mainClock.autoAdvance = false
        var pressed = false
        try {
            compose.onNodeWithTag("task-columns").performTouchInput {
                down(source.center - row.topLeft); advanceEventTime(700); moveBy(androidx.compose.ui.geometry.Offset(20f, 0f), delayMillis = 100)
            }
            pressed = true
            compose.mainClock.advanceTimeBy(96)
            val cancel = compose.onNodeWithTag("task-drag-cancel-zone").fetchSemanticsNode().boundsInRoot
            compose.onNodeWithTag("task-columns").performTouchInput { moveTo(cancel.center - row.topLeft, delayMillis = 100); up() }
            pressed = false
            compose.mainClock.advanceTimeBy(96)
        } finally {
            if (pressed) compose.onNodeWithTag("task-columns").performTouchInput { cancel() }
            compose.mainClock.autoAdvance = true
        }
        assertEquals(beforeCancel, container.taskRepository.snapshot())
        val destination = compose.onNodeWithTag("task-column-tag:status-2").fetchSemanticsNode().boundsInRoot
        val target = androidx.compose.ui.geometry.Offset(minOf(destination.right, row.right) - 8f, destination.top + 150f)
        compose.onNodeWithTag("task-columns").performTouchInput {
            down(source.center - row.topLeft); advanceEventTime(700); moveTo(target - row.topLeft, delayMillis = 100); up()
        }
        compose.waitUntil(15000) { vm.state.value.snapshot?.assignments?.contains(TaskTagAssignment(id, "status-2")) == true }
        compose.onNodeWithTag("task-columns").performScrollToIndex(2)
        compose.onNodeWithTag("task-card-$id").performClick()
        compose.onNodeWithTag("task-detail-more").performScrollTo().performClick()
        compose.onNodeWithTag("lava-menu-item:task-boards").performClick()
        compose.onNodeWithText(text(R.string.task_board_create)).performScrollTo().performClick()
        createBoard("Phase9 destination $suffix")
        val transfer = hasText(text(R.string.task_editor_transfer_board)) and hasClickAction() and isEnabled()
        compose.waitUntil(15000) { compose.onAllNodes(transfer).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(transfer).performClick()
        compose.waitUntil(15000) { runBlocking {
            val members = container.taskRepository.snapshot().memberships
            BoardMembership(integrationBoards.last(), id) in members && BoardMembership(integrationBoards.first(), id) !in members
        } }
        androidx.test.uiautomator.UiDevice.getInstance(instrumentation).pressBack()
        compose.onNodeWithText(text(R.string.task_editor_close)).performClick()
        compose.waitUntil(15000) { vm.state.value.session.editor == null }
        compose.onNodeWithTag("task-board-menu").performClick()
        compose.onNodeWithTag("lava-menu-item:${integrationBoards.last()}").performClick()
        compose.onNodeWithTag("task-more-menu").performClick()
        compose.onNodeWithTag("lava-menu-item:select-tasks").performClick()
        compose.onNodeWithTag("task-select-all").performClick()
        compose.onNodeWithTag("task-batch-actions").performClick()
        compose.onNodeWithTag("batch-action").performClick()
        compose.onNodeWithText(text(R.string.task_actions_complete)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.task_actions_apply)).performClick()
        compose.waitUntil(15000) { vm.state.value.snapshot?.isCompleted(id) == true }
        compose.onNodeWithTag("batch-action").assertDoesNotExist()
        val result = container.taskRepository.snapshot()
        assertEquals(1, result.tasks.values.count { it.title == "Phase9 new $suffix" })
        assertTrue(BoardMembership("global", id) in result.memberships)
        assertEquals("# Integrated $suffix", result.tasks.getValue(id).description)
        assertEquals("2026-10-30", container.taskRepository.time.dateOf(result.tasks.getValue(id).dueAtUtcMillis!!).toString())
        capture("phase9-create-drag-transfer-batch")
        Unit
    }

    private fun capture(label: String) {
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        val name = "${args.getString("taskVisualRun") ?: "default"}-${testName.methodName}-$label.png"
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "phase4-visual").apply { mkdirs() }
        File(directory, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
    @After fun cleanup() = runBlocking {
        runCatching { capture("end") }
        compose.runOnUiThread { compose.activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(compose.activity.window.decorView.windowToken, 0) }
        compose.runOnUiThread { compose.activity.setContent {} }
        val fixtureNotes = integrationNoteIds + listOfNotNull(noteId)
        compose.runOnUiThread {
            val refs = workspace.managerState.value.workspaces.values.flatMap { ws ->
                ws.panes.values.flatMap { pane -> pane.tabIds.mapNotNull { id ->
                    ws.tabs[id]?.takeIf { it.noteId in fixtureNotes }?.let { WorkspaceTabRef(ws.workspaceId, pane.paneId, it.tabId, it.noteId) }
                } }
            }
            refs.forEach(workspace::close)
        }
        compose.waitForIdle()
        val integrationIds = container.taskRepository.snapshot().memberships.filter { it.boardId in integrationBoards }.map { it.taskId }.toSet()
        if (integrationIds.isNotEmpty()) { container.taskRepository.delete(integrationIds); container.taskRepository.permanentlyDelete(integrationIds) }
        integrationBoards.forEach { if (it in container.taskRepository.snapshot().boards) container.taskRepository.deleteBoard(it) }
        taskId?.let { id -> container.taskRepository.delete(setOf(id)); container.taskRepository.permanentlyDelete(setOf(id)) }
        folderId?.let { id -> library.deleteFolderSubtree(id); library.permanentlyDeleteFolderSubtree(id) }
        previousScope?.let { container.taskRepository.classifyBoard("global", it) }
        previousViews?.let { views ->
            container.taskViewPreferences.setView("global", views.boards["global"] ?: TaskViewPreference())
            views.selectedBoardId?.let { container.taskViewPreferences.selectBoard(it) }
        }
        Unit
    }
}
