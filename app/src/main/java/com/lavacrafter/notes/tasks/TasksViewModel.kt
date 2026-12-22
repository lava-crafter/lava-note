// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.lavacrafter.notes.tasks.domain.TaskRepository
import com.lavacrafter.notes.tasks.domain.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.util.UUID

/** Back-stack scoped browser state; explicit repository writes remain the only mutation boundary. */
class TasksViewModel(
    val repository: TaskRepository,
    private val preferences: TaskViewPreferenceStore,
    private val handle: SavedStateHandle = SavedStateHandle(),
    timeSignals: Flow<Unit> = flowOf(Unit),
) : ViewModel() {
    private val json = Json { encodeDefaults = true }
    private var session = handle.get<String>("task.browser.session")?.let { json.decodeFromString<TaskBrowserSession>(it) } ?: TaskBrowserSession()
    private var snapshot: TaskSnapshot? = null
    private var preference = TaskViewPreferences()
    private var preferencesLoaded = false
    private val _state = MutableStateFlow(TaskBrowserState(session = session))
    val state = _state.asStateFlow()
    init {
        run {
            repository.observe().collect { snapshot = it; render() }
        }
        run { preferences.values.collect { preference = it; preferencesLoaded = true; render() } }
        run { timeSignals.collect { render() } }
    }
    private fun run(block: suspend () -> Unit) = viewModelScope.launch {
        try { block() } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { _state.value = _state.value.copy(loading = false, error = failure.message ?: "Operation failed") }
    }
    private fun render() {
        val data = snapshot ?: return
        if (!preferencesLoaded) return
        val boardId = session.boardId?.takeIf { it in data.boards } ?: preference.selectedBoardId?.takeIf { it in data.boards } ?: data.roles.globalBoardId
        session = session.copy(boardId = boardId, requiredTagIds = session.requiredTagIds.intersect(data.tags.keys))
        rememberSession()
        var view = preference.boards[boardId] ?: TaskViewPreference()
        if (view.mode == TaskViewMode.GROUPED && view.groupId !in data.groups) view = view.copy(groupId = data.roles.statusGroupId)
        val projection = TaskProjection(repository.time)
        val filter = TaskFilter(session.search, session.requiredTagIds, session.completed)
        val columns = when (view.mode) {
            TaskViewMode.BOARD -> projection.board(data, boardId, filter, session.dateHighlight())
            TaskViewMode.GROUPED -> projection.grouped(data, view.groupId ?: data.roles.statusGroupId, boardId, filter, session.dateHighlight())
            TaskViewMode.TRASH -> emptyList()
        }
        val trash = data.tasks.values.filter { it.deletedAtUtcMillis != null }
            .filter { session.search.isBlank() || it.title.contains(session.search.trim(), true) || it.description.contains(session.search.trim(), true) }
            .filter { session.completed == null || data.isCompleted(it.id) == session.completed }
            .filter { task -> session.requiredTagIds.all { TaskTagAssignment(task.id, it) in data.assignments } }
            .sortedWith(compareByDescending<TaskRecord> { it.deletedAtUtcMillis }.thenBy { it.id })
        _state.value = _state.value.copy(snapshot = data, session = session, view = view, columns = columns, trash = trash, loading = false)
    }
    private fun rememberSession() { handle["task.browser.session"] = json.encodeToString(session) }
    private fun editSession(block: (TaskBrowserSession) -> TaskBrowserSession) { session = block(session); rememberSession(); render() }
    /**
     * Opens the recent board, clearing filters. With [taskId], also opens that task, on the recent board
     * when the task is on it and otherwise on the global board, which holds every task. Returns false
     * when the task no longer exists or is in Trash; the board is opened anyway.
     */
    suspend fun openRecentBoard(request: Long, taskId: String? = null): Boolean {
        if (request == handle.get<Long>("task.shortcut.handled")) return true
        val data = repository.snapshot()
        val latestPreferences = preferences.values.first()
        val recent = com.lavacrafter.notes.tasks.shortcuts.recentTaskBoard(data, latestPreferences)
        val task = taskId?.let { data.tasks[it] }?.takeIf { it.deletedAtUtcMillis == null }
        val board = if (task == null || BoardMembership(recent.id, task.id) in data.memberships) recent
            else data.boards.getValue(data.roles.globalBoardId)
        session = TaskBrowserSession(boardId = board.id,
            editor = task?.let { TaskEditorRequest(UUID.randomUUID().toString(), it.id, board.id) })
        snapshot = data
        preference = latestPreferences.copy(selectedBoardId = board.id,
            boards = latestPreferences.boards + (board.id to TaskViewPreference()))
        preferencesLoaded = true
        preferences.setView(board.id, TaskViewPreference())
        preferences.selectBoard(board.id)
        handle["task.shortcut.handled"] = request
        render()
        return taskId == null || task != null
    }
    fun selectBoard(id: String) { editSession { it.copy(boardId = id) }; run { preferences.selectBoard(id) } }
    fun markBoardVisited() {
        val id = session.boardId ?: return
        if (id != preference.selectedBoardId) run { preferences.selectBoard(id) }
    }
    fun setSearch(value: String) = editSession { it.copy(search = value) }
    fun setRequiredTags(ids: Set<String>) = editSession { it.copy(requiredTagIds = ids) }
    fun setCompleted(value: Boolean?) = editSession { it.copy(completed = value) }
    fun setHighlight(value: DateHighlight) = editSession { it.copy(highlight = when (value) {
        DateHighlight.None -> null; DateHighlight.Today -> "today"; is DateHighlight.Selected -> value.date.toString()
    }) }
    fun setView(mode: TaskViewMode, groupId: String? = null) { val id = session.boardId ?: return; run { preferences.setView(id, TaskViewPreference(mode, groupId)); } }
    fun dismissError() { _state.value = _state.value.copy(error = null) }
    fun refresh() = run { snapshot = repository.snapshot(); render() }
    fun openTask(id: String) { editSession { it.copy(editor = TaskEditorRequest(UUID.randomUUID().toString(), id, it.boardId)) } }
    fun newTask(columnKey: String? = null) { editSession { it.copy(editor = TaskEditorRequest(UUID.randomUUID().toString(), boardId = it.boardId,
        columnKey = columnKey.takeIf { _state.value.view.mode == TaskViewMode.BOARD })) } }
    fun closeEditor() { editSession { it.copy(editor = null) }; refresh() }
    fun execute(block: suspend TaskRepository.() -> Unit) {
        if (_state.value.busy) return
        _state.value = _state.value.copy(busy = true, error = null)
        run { try { repository.block(); snapshot = repository.snapshot(); render() } finally { _state.value = _state.value.copy(busy = false) } }
    }
    fun createBoard(name: String) = execute {
        val id = createBoard(name, TaskScopes.tags(snapshot().roles.statusGroupId))
        // Writing the preferences renders again, possibly before observe() reports the new board;
        // render() falls back to another board when the selected one is not in the snapshot.
        snapshot = snapshot()
        session = TaskBrowserSession(boardId = id)
        preferences.selectBoard(id)
        preferences.setView(id, TaskViewPreference())
    }
    fun setSort(value: TaskSort) { val id = session.boardId ?: return; execute { setSort(id, value) } }
    fun complete(id: String) = execute { complete(id) }
    fun reopen(id: String) = execute { reopen(id) }
    fun copyTask(id: String) { val board = session.boardId ?: return; execute { copy(id, board) } }
    fun deleteTask(id: String) = execute { delete(setOf(id)) }
    fun restoreTask(id: String) = execute { restore(setOf(id)) }
    fun permanentlyDeleteTask(id: String) = execute { permanentlyDelete(setOf(id)) }
    fun dropTask(command: TaskDrop) = execute { drop(command) }
    fun batchTasks(ids: Set<String>, operations: List<TaskBatchOperation>) {
        val selection = ids.toSet()
        val commands = operations.toList()
        if (selection.isNotEmpty() && commands.isNotEmpty()) execute { batch(selection, commands); _state.value = _state.value.copy(batchRevision = _state.value.batchRevision + 1, error = null) }
    }
}
