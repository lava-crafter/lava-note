// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation3.runtime.entryProvider
import com.lavacrafter.notes.app.AppKey
import com.lavacrafter.notes.app.AppNavigator
import com.lavacrafter.notes.app.LavaNavDisplay
import com.lavacrafter.notes.app.ResetWhenReopened
import com.lavacrafter.notes.app.TaskShortcutDelivery
import com.lavacrafter.notes.app.TopLevel
import com.lavacrafter.notes.app.topLevelRoot
import com.lavacrafter.notes.app.WithoutTransition
import com.lavacrafter.notes.app.rememberAppNavigator
import com.lavacrafter.notes.references.TargetResolvers
import com.lavacrafter.notes.tasks.domain.TaskDefaults
import com.lavacrafter.notes.tasks.domain.TaskSnapshot
import com.lavacrafter.notes.tasks.domain.TaskStore
import com.lavacrafter.notes.tasks.domain.TaskRepository
import com.lavacrafter.notes.tasks.shortcuts.TaskOpenRequest
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The Tasks screen and the other destinations on the real navigation: view models and saved state
 * follow the back stacks, also while a stack is switched away and when a key moves between stacks.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TaskReturnNavigationTest {
    @get:Rule val compose = createComposeRule()

    private class Store : TaskStore {
        val state = MutableStateFlow(TaskDefaults.snapshot())
        override suspend fun snapshot() = state.value
        override fun observe() = state
        override suspend fun <T> transaction(block: suspend (TaskSnapshot) -> Pair<TaskSnapshot, T>): T {
            val (next, result) = block(state.value)
            state.value = next
            return result
        }
    }

    private class Preferences : TaskViewPreferenceStore {
        override val values = MutableStateFlow(TaskViewPreferences())
        override suspend fun selectBoard(boardId: String) { values.value = values.value.copy(selectedBoardId = boardId) }
        override suspend fun setView(boardId: String, setting: TaskViewPreference) {
            values.value = values.value.copy(boards = values.value.boards + (boardId to setting))
        }
    }

    private class Owner : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }

    private val repository = TaskRepository(Store(), targets = TargetResolvers(emptyList()))
    private val preferences = Preferences()
    private lateinit var navigator: AppNavigator
    private var tasks: TasksViewModel? = null
    private var draft: MutableState<String>? = null
    private var borrowed: Borrowed? = null

    private class Borrowed(val handle: SavedStateHandle) : ViewModel()

    /** Stands in for the workspace entry's own view model (the workspace library's). */
    private class WorkspaceScreen : ViewModel()
    private var workspace: WorkspaceScreen? = null
    private var workspaceDraft: MutableState<String>? = null

    /** Stands in for the home screen's library view model and its saved state. */
    private class HomeScreen : ViewModel() { var folder = 0L }
    private var home: HomeScreen? = null
    private var homeDraft: MutableState<String>? = null

    /** Stands in for the folder screen's library view model: the folder it shows. */
    private class FolderScreen(var shown: Long) : ViewModel()
    private var folder: FolderScreen? = null

    /** The app's destinations, with a Tasks screen built the way the app builds it. */
    private val entries = entryProvider<AppKey> {
        entry<AppKey.Recent>(metadata = topLevelRoot(TopLevel.Recent)) { }
        entry<AppKey.Home>(metadata = topLevelRoot(TopLevel.Home)) {
            home = viewModel { HomeScreen() }
            homeDraft = rememberSaveable { mutableStateOf("") }
        }
        entry<AppKey.Settings>(metadata = topLevelRoot(TopLevel.Settings)) { }
        entry<AppKey.TaskFolder> { key ->
            val screen = viewModel { FolderScreen(key.folderId) }
            folder = screen
            ResetWhenReopened(navigator, key) { screen.shown = key.folderId }
        }
        entry<AppKey.Workspace>(metadata = WithoutTransition) {
            // As the workspace task editor does: its own store, the entry's creation extras.
            val parent = LocalViewModelStoreOwner.current as HasDefaultViewModelProviderFactory
            val store = androidx.compose.runtime.remember { Owner() }
            borrowed = viewModel(viewModelStoreOwner = store, extras = parent.defaultViewModelCreationExtras,
                factory = viewModelFactory { initializer { Borrowed(createSavedStateHandle()) } })
            workspace = viewModel { WorkspaceScreen() }
            workspaceDraft = rememberSaveable { mutableStateOf("") }
        }
        entry<AppKey.Tasks>(metadata = topLevelRoot(TopLevel.Tasks)) {
            tasks = viewModel { TasksViewModel(repository, preferences, createSavedStateHandle()) }
            draft = rememberSaveable { mutableStateOf("") }
        }
    }

    private fun show(start: TopLevel = TopLevel.Home) {
        compose.setContent {
            val nav = androidx.compose.runtime.remember { AppNavigator(start) }
            navigator = nav
            LavaNavDisplay(nav.allKeys, nav.displayed, nav::back, entryProvider = entries)
        }
        compose.waitForIdle()
    }

    private fun search() = tasks!!.state.value.session.search

    private fun waitForTasks() = compose.waitUntil(5_000) { tasks?.state?.value?.loading == false }

    @Test
    fun switchingAwayAndBackKeepsTheTasksScreen() {
        show()
        compose.runOnIdle { navigator.selectTab(TopLevel.Tasks) }
        waitForTasks()
        val original = tasks!!
        compose.runOnIdle {
            original.setSearch("needle")
            draft!!.value = "kept"
            navigator.selectTab(TopLevel.Recent)
        }
        compose.runOnIdle { navigator.selectTab(TopLevel.Settings) }
        compose.runOnIdle { navigator.selectTab(TopLevel.Tasks) }
        compose.runOnIdle {
            assertSame(original, tasks)
            assertEquals("needle", search())
            assertEquals("kept", draft!!.value)
        }
    }

    @Test
    fun theStartDestinationKeepsItsStateWhileAnotherOneIsShown() {
        show(TopLevel.Home)
        val original = compose.runOnIdle { home!! }
        compose.runOnIdle {
            original.folder = 5
            homeDraft!!.value = "home"
            navigator.selectTab(TopLevel.Tasks)
        }
        waitForTasks()
        compose.runOnIdle { navigator.back() }
        compose.runOnIdle {
            assertEquals(AppKey.Home, navigator.current)
            assertSame(original, home)
            assertEquals(5L, original.folder)
            assertEquals("home", homeDraft!!.value)
        }
    }

    /** One set of entry decorators over the keys of every stack: a key moved between stacks keeps its state. */
    @Test
    fun workspaceMovedToAnotherStackKeepsItsViewModelAndSavedState() {
        show(TopLevel.Recent)
        compose.runOnIdle { navigator.open(AppKey.Workspace) }
        val original = compose.runOnIdle { workspace!! }
        compose.runOnIdle {
            workspaceDraft!!.value = "dialog text"
            navigator.selectTab(TopLevel.Tasks)
        }
        waitForTasks()
        compose.runOnIdle { navigator.open(AppKey.Workspace) }
        compose.runOnIdle {
            assertEquals(listOf(AppKey.Recent), navigator.stack(TopLevel.Recent))
            assertEquals(listOf(AppKey.Tasks, AppKey.Workspace), navigator.stack(TopLevel.Tasks))
            assertSame(original, workspace)
            assertEquals("dialog text", workspaceDraft!!.value)
        }
        // Leaving it for real clears it: a later workspace entry starts fresh.
        compose.runOnIdle { navigator.returnFromWorkspace() }
        compose.runOnIdle { navigator.open(AppKey.Workspace) }
        compose.runOnIdle {
            assertNotSame(original, workspace)
            assertEquals("", workspaceDraft!!.value)
        }
    }

    @Test
    fun emptyWorkspaceReturnsToTheSameTasksScreen() {
        show()
        compose.runOnIdle { navigator.selectTab(TopLevel.Tasks) }
        waitForTasks()
        val original = tasks!!
        compose.runOnIdle {
            original.setSearch("needle")
            draft!!.value = "same-editor-session"
            navigator.open(AppKey.Workspace)
        }
        compose.runOnIdle { navigator.returnFromWorkspace() }
        compose.runOnIdle {
            assertEquals(AppKey.Tasks, navigator.current)
            assertSame(original, tasks)
            assertEquals("needle", search())
            assertEquals("same-editor-session", draft!!.value)
        }
    }

    @Test
    fun shortcutOverTheWorkspaceReusesTheTasksScreen() {
        show(TopLevel.Recent)
        compose.runOnIdle { navigator.selectTab(TopLevel.Tasks) }
        waitForTasks()
        val original = tasks!!
        compose.runOnIdle {
            original.setSearch("needle")
            navigator.selectTab(TopLevel.Recent)
        }
        compose.runOnIdle { navigator.open(AppKey.Workspace) }
        compose.runOnIdle { navigator.openTasks(TaskOpenRequest("task-a")) }
        compose.runOnIdle {
            assertEquals(listOf(AppKey.Recent, AppKey.Workspace, AppKey.Tasks), navigator.displayed)
            assertSame(original, tasks)
            assertEquals("needle", search())
        }
        compose.runOnIdle { navigator.back() }
        compose.runOnIdle { assertEquals(AppKey.Workspace, navigator.current) }
    }

    @Test
    fun workspaceEntryLendsItsCreationExtrasForSavedState() {
        show()
        compose.runOnIdle { navigator.open(AppKey.Workspace) }
        compose.runOnIdle {
            borrowed!!.handle["draft"] = "kept"
            assertEquals("kept", borrowed!!.handle.get<String>("draft"))
        }
    }

    @Test
    fun taskFolderOpenedAgainFromTheWorkspaceShowsItsFolder() {
        show()
        compose.runOnIdle { navigator.selectTab(TopLevel.Tasks) }
        compose.runOnIdle { navigator.open(AppKey.TaskFolder(1)) }
        val original = compose.runOnIdle { folder!! }
        compose.runOnIdle {
            original.shown = 3 // browsed into a subfolder
            navigator.open(AppKey.Workspace)
        }
        compose.runOnIdle { navigator.open(AppKey.TaskFolder(1)) }
        compose.runOnIdle {
            assertEquals(listOf(AppKey.Tasks, AppKey.Workspace, AppKey.TaskFolder(1)), navigator.stack(TopLevel.Tasks))
            assertSame(original, folder)
            assertEquals(1L, original.shown)
            assertEquals(false, navigator.isReopened(AppKey.TaskFolder(1)))
        }
        // Coming back to it with back keeps its place.
        compose.runOnIdle {
            original.shown = 4
            navigator.open(AppKey.Workspace)
        }
        compose.runOnIdle { navigator.back() }
        compose.runOnIdle {
            assertEquals(AppKey.TaskFolder(1), navigator.current)
            assertEquals(4L, original.shown)
        }
    }

    @Test
    fun taskFolderMovedFromAnotherStackShowsItsFolder() {
        show()
        compose.runOnIdle { navigator.selectTab(TopLevel.Tasks) }
        compose.runOnIdle { navigator.open(AppKey.TaskFolder(1)) }
        val original = compose.runOnIdle { folder!! }
        compose.runOnIdle {
            original.shown = 3
            navigator.selectTab(TopLevel.Home)
        }
        compose.runOnIdle { navigator.open(AppKey.Workspace) }
        compose.runOnIdle { navigator.open(AppKey.TaskFolder(1)) }
        compose.runOnIdle {
            assertEquals(listOf(AppKey.Home, AppKey.Workspace, AppKey.TaskFolder(1)), navigator.stack(TopLevel.Home))
            assertSame(original, folder)
            assertEquals(1L, original.shown)
        }
    }

    /**
     * Process death: saved state is restored into a new composition whose view model store is
     * new as well, so nothing survives in memory.
     */
    @Test
    fun stacksAndTaskBrowserStateSurviveProcessDeathWithTasksInTheBackground() {
        val restoration = StateRestorationTester(compose)
        var owner: ViewModelStoreOwner = Owner()
        restoration.setContent {
            CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                val nav = rememberAppNavigator(TopLevel.Recent)
                navigator = nav
                LavaNavDisplay(nav.allKeys, nav.displayed, nav::back, entryProvider = entries)
            }
        }
        compose.runOnIdle { navigator.openTasks(TaskOpenRequest("task-a")) }
        waitForTasks()
        val beforeDeath = tasks!!
        compose.runOnIdle {
            beforeDeath.setSearch("needle")
            draft!!.value = "typed"
        }

        owner = Owner()
        tasks = null
        restoration.emulateSavedInstanceStateRestore()
        waitForTasks()
        compose.runOnIdle {
            assertEquals(listOf(AppKey.Recent, AppKey.Tasks), navigator.displayed)
            assertEquals(TaskShortcutDelivery(1, "task-a"), navigator.shortcutDelivery)
            assertNotSame(beforeDeath, tasks)
            assertEquals("needle", search())
            assertEquals("typed", draft!!.value)
        }

        // Tasks switched away when the process dies comes back too, with every stack.
        compose.runOnIdle { navigator.open(AppKey.TaskFolder(9)) }
        compose.runOnIdle { navigator.selectTab(TopLevel.Home) }
        compose.runOnIdle { navigator.open(AppKey.Workspace) }
        compose.runOnIdle { navigator.selectTab(TopLevel.Settings) }
        owner = Owner()
        tasks = null
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle {
            assertEquals(TopLevel.Recent, navigator.start)
            assertEquals(TopLevel.Settings, navigator.currentTab)
            assertEquals(listOf(AppKey.Tasks, AppKey.TaskFolder(9)), navigator.stack(TopLevel.Tasks))
            assertEquals(listOf(AppKey.Home, AppKey.Workspace), navigator.stack(TopLevel.Home))
            assertEquals(listOf(AppKey.Recent, AppKey.Settings), navigator.displayed)
            navigator.selectTab(TopLevel.Tasks)
        }
        compose.runOnIdle { navigator.popTo(AppKey.Tasks) }
        waitForTasks()
        compose.runOnIdle {
            assertEquals("needle", search())
            assertEquals("typed", draft!!.value)
        }
    }
}
