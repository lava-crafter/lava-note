// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.references.TargetResolvers
import org.robolectric.RuntimeEnvironment
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import android.os.Looper
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit
import java.util.UUID
import java.time.*
import kotlinx.coroutines.flow.MutableSharedFlow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24])
class TasksViewModelTest {
    private class ObservableStore(initial: TaskSnapshot = TaskDefaults.snapshot()) : TaskStore {
        val state = MutableStateFlow(initial)
        override suspend fun snapshot() = state.value
        override fun observe() = state
        override suspend fun <T> transaction(block: suspend (TaskSnapshot) -> Pair<TaskSnapshot, T>): T {
            val (next, result) = block(state.value)
            state.value = next
            return result
        }
    }
    private class Preferences : TaskViewPreferenceStore {
        val value = MutableStateFlow(TaskViewPreferences())
        override val values = value
        override suspend fun selectBoard(boardId: String) { value.value = value.value.copy(selectedBoardId = boardId) }
        override suspend fun setView(boardId: String, setting: TaskViewPreference) {
            value.value = value.value.copy(boards = value.value.boards + (boardId to setting))
        }
    }

    /** Commits writes at once but publishes them to observers only when the test says so, like a late database notification. */
    private class LateObservedStore : TaskStore {
        private var committed = TaskDefaults.snapshot()
        private val observed = MutableStateFlow(committed)
        fun publish() { observed.value = committed }
        override suspend fun snapshot() = committed
        override fun observe() = observed
        override suspend fun <T> transaction(block: suspend (TaskSnapshot) -> Pair<TaskSnapshot, T>): T {
            val (next, result) = block(committed)
            committed = next
            return result
        }
    }
    /** Publishes a selected board to collectors, then keeps the caller suspended until [written] completes. */
    private class SlowPreferences(private val delegate: Preferences = Preferences()) : TaskViewPreferenceStore by delegate {
        val written = CompletableDeferred<Unit>()
        val selected get() = delegate.value.value.selectedBoardId
        override suspend fun selectBoard(boardId: String) { delegate.selectBoard(boardId); written.await() }
    }

    private fun settle() {
        repeat(8) { shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS) }
    }

    @Test fun sessionFiltersAndEditorRequestSurviveSavedStateRecreationSeparatelyFromPreferences() = runBlocking {
        val repo = TaskRepository(ObservableStore(), targets = TargetResolvers(emptyList()))
        val prefs = Preferences()
        val saved = SavedStateHandle()
        val store = ViewModelStore()
        val first = TasksViewModel(repo, prefs, saved)
        store.put("first", first)
        withTimeout(5_000) { while (first.state.value.loading) { settle(); delay(1) } }
        first.setSearch("needle")
        first.setRequiredTags(setOf("category-1"))
        first.setCompleted(true)
        first.newTask("fallback")
        val session = first.state.value.session
        assertEquals("needle", session.search)
        assertEquals(setOf("category-1"), session.requiredTagIds)
        assertEquals(true, session.completed)
        val editor = session.editor
        store.clear()

        val restored = TasksViewModel(repo, prefs, SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        store.put("restored", restored)
        withTimeout(5_000) { while (restored.state.value.loading) { settle(); delay(1) } }
        assertEquals(session.copy(boardId = "global"), restored.state.value.session)
        assertNotNull(editor)
        assertEquals(TaskViewPreferences(), prefs.value.value)
        store.clear()
    }

    @Test fun sortingWritesPersistedForEverySortValue() = runBlocking {
        val backing = ObservableStore()
        val repo = TaskRepository(backing, targets = TargetResolvers(emptyList()))
        TaskSort.entries.forEach { sort ->
            repo.setSort("global", sort)
            assertEquals(sort, backing.state.value.boards.getValue("global").sort)
        }
        assertEquals(TaskSort.TITLE, backing.state.value.boards.getValue("global").sort)
    }

    @Test fun repositoryObservePublishesExternalTransaction() = runBlocking {
        val backing = ObservableStore()
        val repo = TaskRepository(backing, targets = TargetResolvers(emptyList()))
        val prefs = Preferences()
        val vm = TasksViewModel(repo, prefs)
        val store = ViewModelStore().also { it.put("vm", vm) }
        withTimeout(5_000) { while (vm.state.value.loading) { settle(); delay(1) } }
        backing.transaction { before -> before.copy(tasks = before.tasks + ("external" to TaskRecord("external", "External", 1, 1))) to Unit }
        withTimeout(5_000) { while (vm.state.value.snapshot?.tasks?.containsKey("external") != true) { settle(); delay(1) } }
        assertTrue(vm.state.value.snapshot!!.tasks.containsKey("external"))
        store.clear()
    }

    @Test fun datastorePreferencesSurviveNewStoreInstanceOnSameApplication() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val first = DataStoreTaskViewPreferences(context)
        val board = "view-test-${UUID.randomUUID()}"
        first.setView(board, TaskViewPreference(TaskViewMode.GROUPED, "category"))
        first.selectBoard(board)
        val restored = DataStoreTaskViewPreferences(context).values.first { it.selectedBoardId == board }
        assertEquals(TaskViewPreference(TaskViewMode.GROUPED, "category"), restored.boards[board])
    }

    private suspend fun await(condition: () -> Boolean) { withTimeout(5_000) { while (!condition()) { settle(); delay(1) } } }
    @Test fun classificationRoundTripAndGroupedListPreserveConfigurationAndManualOrder() = runBlocking {
        val backing = ObservableStore()
        val repo = TaskRepository(backing, targets = TargetResolvers(emptyList()))
        repo.classifyBoard("global", TaskScopes.tags("category"))
        repo.configureColumns("global", "category", listOf("category-2" to "Alias", "category-1" to null), TaskScopes.tag("category-2"))
        repo.create(NewTask("Two columns", tagIds = setOf("category-1", "category-2")))
        val before = repo.snapshot()
        val prefs = Preferences()
        val vm = TasksViewModel(repo, prefs)
        val owners = ViewModelStore().also { it.put("vm", vm) }
        try {
            await { !vm.state.value.loading }
            assertEquals(listOf("Alias", "coding"), vm.state.value.columns.take(2).map { it.title })
            assertEquals(2, vm.state.value.columns.sumOf { it.tasks.size })
            vm.setView(TaskViewMode.GROUPED, before.roles.statusGroupId)
            await { vm.state.value.view.mode == TaskViewMode.GROUPED }
            assertEquals(TaskScopes.tags("category"), repo.snapshot().boards.getValue("global").activeScope)
            repo.classifyBoard("global", TaskScopes.DATES)
            repo.classifyBoard("global", TaskScopes.tags("category"))
            vm.setView(TaskViewMode.BOARD)
            await { vm.state.value.view.mode == TaskViewMode.BOARD && vm.state.value.columns.firstOrNull()?.title == "Alias" }
            assertEquals(before.columns, repo.snapshot().columns)
            assertEquals(before.orders, repo.snapshot().orders)
            assertEquals(before.configurations.first { it.scope == TaskScopes.tags("category") }, repo.snapshot().configurations.first { it.scope == TaskScopes.tags("category") })
        } finally { owners.clear() }
    }
    @Test fun emptyDateHighlightDoesNotHideCompletedTasksAndCancelRestoresColumnOrder() = runBlocking {
        val repo = TaskRepository(ObservableStore(), targets = TargetResolvers(emptyList()))
        repo.classifyBoard("global", TaskScopes.DATES)
        val task = repo.create(NewTask("Completed without date"))
        repo.complete(task)
        val vm = TasksViewModel(repo, Preferences())
        val owner = ViewModelStore().also { it.put("vm", vm) }
        try {
            await { !vm.state.value.loading }
            val original = vm.state.value.columns
            val manual = LocalDate.of(2027, 1, 2)
            vm.setHighlight(DateHighlight.Selected(manual))
            assertEquals(TaskScopes.date(manual), vm.state.value.columns.first().key)
            assertTrue(vm.state.value.columns.first().tasks.isEmpty())
            assertTrue(vm.state.value.columns.flatMap { it.tasks }.any { it.task.id == task })
            vm.setHighlight(DateHighlight.None)
            assertEquals(original, vm.state.value.columns)
        } finally { owner.clear() }
    }
    @Test fun timeSignalsAndForegroundRefreshReprojectTodayButManualDateStaysFixed() = runBlocking {
        var instant = Instant.parse("2026-10-07T23:30:00Z")
        var zone = ZoneId.of("UTC")
        val clock = object : Clock() {
            override fun getZone() = ZoneOffset.UTC
            override fun withZone(zone: ZoneId): Clock = this
            override fun instant() = instant
        }
        val repo = TaskRepository(ObservableStore(), TaskTime(clock) { zone }, TargetResolvers(emptyList()))
        repo.classifyBoard("global", TaskScopes.DATES)
        val signals = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val vm = TasksViewModel(repo, Preferences(), timeSignals = signals)
        val owner = ViewModelStore().also { it.put("vm", vm) }
        try {
            await { !vm.state.value.loading }
            vm.setHighlight(DateHighlight.Today)
            assertEquals("date:2026-10-07", vm.state.value.columns.first().key)
            instant = instant.plusSeconds(3600)
            signals.emit(Unit)
            await { vm.state.value.columns.first().key == "date:2026-10-08" }
            zone = ZoneId.of("America/Los_Angeles")
            vm.refresh()
            await { vm.state.value.columns.first().key == "date:2026-10-07" }
            vm.setHighlight(DateHighlight.Selected(LocalDate.of(2028, 1, 1)))
            instant = instant.plusSeconds(86400)
            signals.emit(Unit); settle()
            assertEquals("date:2028-01-01", vm.state.value.columns.first().key)
        } finally { owner.clear() }
    }
    @Test fun newBoardStaysSelectedWhenPreferencesArriveBeforeTheBoardList() = runBlocking {
        val backing = LateObservedStore()
        val repo = TaskRepository(backing, targets = TargetResolvers(emptyList()))
        val prefs = SlowPreferences()
        val vm = TasksViewModel(repo, prefs)
        val owner = ViewModelStore().also { it.put("vm", vm) }
        try {
            await { !vm.state.value.loading }
            vm.createBoard("New board")
            await { prefs.selected != null }
            settle() // The view model collects the selected board; the board list has not been published yet.
            val id = repo.snapshot().boards.values.single { it.name == "New board" }.id
            assertEquals(id, prefs.selected)
            backing.publish()
            settle()
            prefs.written.complete(Unit)
            await { !vm.state.value.busy }
            assertTrue(id in vm.state.value.snapshot!!.boards)
            assertEquals(id, vm.state.value.session.boardId)
        } finally { owner.clear() }
    }
    @Test fun deletingTheSelectedBoardFallsBackToTheGlobalBoard() = runBlocking {
        val repo = TaskRepository(ObservableStore(), targets = TargetResolvers(emptyList()))
        val prefs = Preferences()
        val vm = TasksViewModel(repo, prefs)
        val owner = ViewModelStore().also { it.put("vm", vm) }
        try {
            await { !vm.state.value.loading }
            vm.createBoard("Short-lived board")
            await { !vm.state.value.busy }
            settle()
            val id = repo.snapshot().boards.values.single { it.name == "Short-lived board" }.id
            assertEquals(id, vm.state.value.session.boardId)
            repo.deleteBoard(id)
            await { vm.state.value.snapshot?.boards?.containsKey(id) == false }
            assertEquals(id, prefs.value.value.selectedBoardId)
            assertEquals("global", vm.state.value.session.boardId)
        } finally { owner.clear() }
    }

    @Test fun theViewOfABoardFollowsItsNewId() = runBlocking {
        val prefs = DataStoreTaskViewPreferences(RuntimeEnvironment.getApplication())
        val (from, to) = "from-${UUID.randomUUID()}" to "to-${UUID.randomUUID()}"
        val view = TaskViewPreference(TaskViewMode.GROUPED, "category")
        prefs.setView(from, view)
        prefs.selectBoard(from)
        prefs.replaceBoard(from, to)
        val after = prefs.values.first()
        assertEquals(to, after.selectedBoardId)
        assertEquals(view, after.boards[to])
        assertTrue(from !in after.boards)
        prefs.replaceBoard("never shown", from)
        assertEquals(after, prefs.values.first())
    }
}
