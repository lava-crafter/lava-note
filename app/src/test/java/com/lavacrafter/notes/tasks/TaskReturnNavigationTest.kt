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

/** The Tasks screen on the real navigation: its view model and saved state follow the back stack. */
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

    /** Stands in for the folder screen's library view model: the folder it shows. */
    private class FolderScreen(var shown: Long) : ViewModel()
    private var folder: FolderScreen? = null

    /** The app's destinations, with a Tasks screen built the way the app builds it. */
    private val entries = entryProvider<AppKey> {
        entry<AppKey.Home> { }
        entry<AppKey.Settings> { }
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
        }
        entry<AppKey.Tasks> {
            tasks = viewModel { TasksViewModel(repository, preferences, createSavedStateHandle()) }
            draft = rememberSaveable { mutableStateOf("") }
        }
    }

    private fun show(vararg start: AppKey) {
        compose.setContent {
            val nav = androidx.compose.runtime.remember { AppNavigator(androidx.navigation3.runtime.NavBackStack(*start)) }
            navigator = nav
            LavaNavDisplay(nav.backStack, nav::back, entryProvider = entries)
        }
        compose.waitForIdle()
    }

    private fun search() = tasks!!.state.value.session.search

    private fun waitForTasks() = compose.waitUntil(5_000) { tasks?.state?.value?.loading == false }

    @Test
    fun emptyWorkspaceReturnsToTheSameTasksScreen() {
        show(AppKey.Home)
        compose.runOnIdle { navigator.open(AppKey.Tasks) }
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
    fun shortcutOverTheWorkspaceReusesTheTasksScreenOnTheStack() {
        show(AppKey.Home, AppKey.Tasks)
        waitForTasks()
        val original = tasks!!
        compose.runOnIdle {
            original.setSearch("needle")
            navigator.open(AppKey.Workspace)
        }
        compose.runOnIdle { navigator.openTasks(TaskOpenRequest("task-a")) }
        compose.runOnIdle {
            assertEquals(listOf(AppKey.Home, AppKey.Workspace, AppKey.Tasks), navigator.backStack.toList())
            assertSame(original, tasks)
            assertEquals("needle", search())
        }
        compose.runOnIdle { navigator.back() }
        compose.runOnIdle { assertEquals(AppKey.Workspace, navigator.current) }
    }

    @Test
    fun workspaceEntryLendsItsCreationExtrasForSavedState() {
        show(AppKey.Home, AppKey.Workspace)
        compose.runOnIdle {
            borrowed!!.handle["draft"] = "kept"
            assertEquals("kept", borrowed!!.handle.get<String>("draft"))
        }
    }

    @Test
    fun tasksScreenLeftAndOpenedAgainStartsFresh() {
        show(AppKey.Home)
        compose.runOnIdle { navigator.open(AppKey.Tasks) }
        waitForTasks()
        val original = tasks!!
        compose.runOnIdle {
            original.setSearch("needle")
            draft!!.value = "left behind"
        }
        compose.runOnIdle { navigator.back() }
        compose.runOnIdle { navigator.open(AppKey.Tasks) }
        waitForTasks()
        compose.runOnIdle {
            assertNotSame(original, tasks)
            assertEquals("", search())
            assertEquals("", draft!!.value)
        }
    }

    @Test
    fun taskFolderOpenedAgainFromTasksShowsItsFolder() {
        show(AppKey.Home)
        compose.runOnIdle { navigator.open(AppKey.TaskFolder(1)) }
        val original = compose.runOnIdle { folder!! }
        compose.runOnIdle {
            original.shown = 3 // browsed into a subfolder
            navigator.openTasks(TaskOpenRequest())
        }
        compose.runOnIdle { navigator.open(AppKey.TaskFolder(1)) }
        compose.runOnIdle {
            assertEquals(listOf(AppKey.Home, AppKey.Tasks, AppKey.TaskFolder(1)), navigator.backStack.toList())
            assertSame(original, folder)
            assertEquals(1L, original.shown)
            assertEquals(false, navigator.isReopened(AppKey.TaskFolder(1)))
        }
        // Coming back to it with back keeps its place.
        compose.runOnIdle {
            original.shown = 4
            navigator.open(AppKey.Settings)
        }
        compose.runOnIdle { navigator.back() }
        compose.runOnIdle {
            assertEquals(AppKey.TaskFolder(1), navigator.current)
            assertEquals(4L, original.shown)
        }
    }

    @Test
    fun taskFolderOpenedAgainFromTheWorkspaceShowsItsFolder() {
        show(AppKey.Home, AppKey.Tasks, AppKey.TaskFolder(1))
        val original = compose.runOnIdle { folder!! }
        compose.runOnIdle {
            original.shown = 3
            navigator.open(AppKey.Workspace)
        }
        compose.runOnIdle { navigator.open(AppKey.TaskFolder(1)) }
        compose.runOnIdle {
            assertEquals(listOf(AppKey.Home, AppKey.Tasks, AppKey.Workspace, AppKey.TaskFolder(1)), navigator.backStack.toList())
            assertSame(original, folder)
            assertEquals(1L, original.shown)
        }
    }

    /**
     * Process death: saved state is restored into a new composition whose view model store is
     * new as well, so nothing survives in memory.
     */
    @Test
    fun backStackAndTaskBrowserStateSurviveProcessDeath() {
        val restoration = StateRestorationTester(compose)
        var owner: ViewModelStoreOwner = Owner()
        restoration.setContent {
            CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                val nav = rememberAppNavigator()
                navigator = nav
                LavaNavDisplay(nav.backStack, nav::back, entryProvider = entries)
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
            assertEquals(listOf(AppKey.Home, AppKey.Tasks), navigator.backStack.toList())
            assertEquals(TaskShortcutDelivery(1, "task-a"), navigator.shortcutDelivery)
            assertNotSame(beforeDeath, tasks)
            assertEquals("needle", search())
            assertEquals("typed", draft!!.value)
        }

        // A Tasks screen that is not on screen when the process dies comes back too.
        compose.runOnIdle { navigator.open(AppKey.TaskFolder(9)) }
        compose.runOnIdle { navigator.open(AppKey.Settings) }
        owner = Owner()
        tasks = null
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle {
            assertEquals(listOf(AppKey.Home, AppKey.Tasks, AppKey.TaskFolder(9), AppKey.Settings), navigator.backStack.toList())
            navigator.popTo(AppKey.Tasks)
        }
        waitForTasks()
        compose.runOnIdle {
            assertEquals("needle", search())
            assertEquals("typed", draft!!.value)
        }
    }
}
