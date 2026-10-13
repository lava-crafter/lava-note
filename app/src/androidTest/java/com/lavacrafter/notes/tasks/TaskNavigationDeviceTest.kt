package com.lavacrafter.notes.tasks

import android.graphics.Bitmap
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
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
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsViewModel
import com.lavacrafter.notes.LibraryViewModel
import com.lavacrafter.notes.app.*
import com.lavacrafter.notes.data.*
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
    private lateinit var nav: NavHostController
    private lateinit var workspace: WorkspaceViewModel
    private var taskId: String? = null
    private var folderId: Long? = null
    private var noteId: Long? = null
    private var previousViews: TaskViewPreferences? = null
    private var previousScope: String? = null
    private val suffix = UUID.randomUUID().toString().take(8)
    private fun text(id: Int) = compose.activity.getString(id)
    private val compact get() = args.getString("taskWindow") == "compact"
    private var wrappedContext by mutableStateOf(false)

    @Before fun prepare() = runBlocking {
        val context = instrumentation.targetContext
        container = AppContainer(context)
        previousViews = container.taskViewPreferences.values.first()
        previousScope = container.taskRepository.snapshot().boards.getValue("global").activeScope
        val database = AppDatabase.getDatabase(context)
        library = LibraryRepository(container.noteDao, NoteContentFileStore(context), container.appPreferences, database, TaskTargetLifecycle(database))
        folderId = library.ensureRootFolder("Phase4 folder $suffix")
        noteId = library.createNote("Phase4 note $suffix", folderId)
        taskId = container.taskRepository.create(NewTask("Phase4 task $suffix", description = "Context preservation", tagIds = setOf("category-1"), links = listOf(
            TaskLinkInput(ObjectIdentity(ObjectKinds.NOTE, noteId.toString()), TaskLinkRoles.DESCRIPTION),
            TaskLinkInput(ObjectIdentity(ObjectKinds.FOLDER, folderId.toString()), TaskLinkRoles.MATERIAL))))
        container.taskViewPreferences.selectBoard("global")
        container.taskViewPreferences.setView("global", TaskViewPreference())
        container.taskRepository.classifyBoard("global", TaskScopes.tags("status"))
        compose.runOnUiThread {
            val provider = ViewModelProvider(compose.activity, container.viewModelFactory)
            workspace = provider[WorkspaceViewModel::class.java]
        }
        compose.setContent {
            val baseDensity = LocalDensity.current
            val baseContext = LocalContext.current
            val wrapper = remember(baseContext) { ContextWrapper(baseContext) }
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, args.getString("taskFontScale")?.toFloat() ?: baseDensity.fontScale),
                LocalContext provides if (wrappedContext) wrapper else baseContext,
            ) {
                LavaTheme(lavaColorScheme(args.getString("taskTheme") == "dark", ""), lavaThemeProfile(UiShapeProfile.EXPRESSIVE)) {
                    nav = rememberNavController()
                    val settings = remember { ViewModelProvider(compose.activity, container.viewModelFactory)[SettingsViewModel::class.java] }
                    val window = if (compact) LavaWindowClass.Compact else calculateLavaWindowClass(compose.activity)
                    androidx.compose.material3.Surface(if (compact) Modifier.width(390.dp).fillMaxHeight() else Modifier.fillMaxSize()) {
                        AppNavHost(nav, window, settings, workspace, container, emptySet(), { _, _ -> }, {}, { _, _ -> })
                    }
                }
            }
        }
    }

    private fun tasks(): TasksViewModel = ViewModelProvider(nav.getBackStackEntry("tasks"), container.viewModelFactory)[TasksViewModel::class.java]
    private fun waitForRoute(route: String) { compose.waitUntil(15_000) { nav.currentDestination?.route == route }; compose.waitForIdle() }
    private fun assertSystemBarsVisible(visible: Boolean) {
        compose.waitUntil(10_000) {
            val insets = androidx.core.view.ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
            insets != null && insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.statusBars()) == visible &&
                insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.navigationBars()) == visible
        }
    }
    private fun enterTasks(): TasksViewModel {
        // Compact mode opens the app's modal drawer first; other modes expose the rail.
        if (compact) compose.onRoot().performTouchInput { swipeRight(startX = 1f, endX = width * .75f) }
        compose.onNodeWithText(text(R.string.task_entry_title)).performClick()
        waitForRoute("tasks")
        lateinit var vm: TasksViewModel
        compose.runOnIdle { vm = tasks() }
        compose.waitUntil(15_000) { !vm.state.value.loading }
        assertSystemBarsVisible(false)
        compose.runOnIdle {
            vm.setSearch(suffix)
            vm.setRequiredTags(setOf("category-1"))
            vm.setCompleted(false)
            vm.setHighlight(DateHighlight.Today)
        }
        capture("browser")
        compose.onNodeWithTag("task-card-$taskId").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("task-editor-title").fetchSemanticsNodes().isNotEmpty() }
        // Link resolution is asynchronous and may finish after the form's initial snapshot.
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text(R.string.task_editor_open)).fetchSemanticsNodes().size == 2 }
        assertSystemBarsVisible(false)
        return vm
    }

    @Test fun noteOpenAndEmptyWorkspaceReturnPreserveEditorSearchFiltersAndEntry() {
        val vm = enterTasks()
        lateinit var original: androidx.navigation.NavBackStackEntry
        compose.runOnIdle { original = nav.getBackStackEntry("tasks") }
        val before = vm.state.value.session
        compose.onNodeWithTag("task-editor-title").performTextReplacement("Unsaved $suffix")
        compose.onAllNodesWithText(text(R.string.task_editor_open)).onFirst().performScrollTo().performClick()
        compose.onNodeWithTag("task-editor-leave-stay").performClick()
        assertEquals("tasks", nav.currentDestination?.route)
        compose.onNodeWithTag("task-editor-title").assertTextContains("Unsaved $suffix")
        compose.onAllNodesWithText(text(R.string.task_editor_open)).onFirst().performScrollTo().performClick()
        compose.onNodeWithTag("task-editor-leave-discard").performClick()
        waitForRoute("workspace")
        assertSystemBarsVisible(false)
        assertTrue(workspace.managerState.value.workspaces.values.flatMap { it.tabs.values }.any { it.noteId == noteId })
        compose.runOnIdle {
            val state = workspace.state.value
            val pane = state.panes.values.first { it.tabIds.isNotEmpty() }
            val tab = state.tabs.getValue(pane.tabIds.first())
            workspace.close(WorkspaceTabRef(state.workspaceId, pane.paneId, tab.tabId, tab.noteId))
        }
        waitForRoute("tasks")
        assertSystemBarsVisible(false)
        assertSame(original, nav.currentBackStackEntry)
        assertEquals(before, vm.state.value.session)
        compose.onNodeWithTag("task-editor-title").assertTextContains("Phase4 task $suffix")
        capture("note-return")
    }

    @Test fun folderOpenUsesInitialSelectionAndBackReturnsToSameTaskDetail() {
        val vm = enterTasks()
        val before = vm.state.value.session
        compose.onAllNodesWithText(text(R.string.task_editor_open)).onLast().performScrollTo().performClick()
        waitForRoute("task-folder/{folderId}")
        assertSystemBarsVisible(true)
        lateinit var libraryVm: LibraryViewModel
        compose.runOnIdle { libraryVm = ViewModelProvider(nav.currentBackStackEntry!!, container.viewModelFactory)[LibraryViewModel::class.java] }
        compose.waitUntil(15_000) { libraryVm.selectedFolderId.value == folderId }
        capture("folder-open")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        waitForRoute("tasks")
        assertSystemBarsVisible(false)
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
        compose.onNodeWithTag("task-editor-save").performScrollTo().assertIsDisplayed()
    }

    @Test fun taskBrowserAndDetailHideSystemBarsAndHomeRestoresThem() {
        assertSystemBarsVisible(true)
        val vm = enterTasks()
        compose.onNodeWithText(text(R.string.task_editor_close)).performClick()
        compose.waitUntil(15_000) { vm.state.value.session.editor == null }
        assertSystemBarsVisible(false)
        capture("browser-system-bars-hidden")
        compose.onNodeWithText("‹").performClick()
        waitForRoute("home")
        assertSystemBarsVisible(true)
        capture("home-system-bars-restored")
    }

    @Test fun taskImmersionUsesActivityEvenWhenComposeContextIsWrapped() {
        compose.runOnIdle { wrappedContext = true }
        assertSystemBarsVisible(true)
        val vm = enterTasks()
        compose.onNodeWithText(text(R.string.task_editor_close)).performClick()
        compose.waitUntil(15_000) { vm.state.value.session.editor == null }
        assertSystemBarsVisible(false)
        compose.onNodeWithText("‹").performClick()
        waitForRoute("home")
        assertSystemBarsVisible(true)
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
