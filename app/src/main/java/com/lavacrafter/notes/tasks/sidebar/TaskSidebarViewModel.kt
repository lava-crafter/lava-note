// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.sidebar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import com.lavacrafter.notes.library.NaturalNameOrder

class TaskSidebarViewModel(
    val repository: TaskRepository,
    private val reverseQuery: ReverseReferenceQuery,
    private val targets: TargetResolvers,
    /** The identity references use for a note's local ID; null once the note is gone. */
    private val noteIdentity: suspend (Long) -> ObjectIdentity?,
    timeSignals: Flow<Unit> = emptyFlow(),
) : ViewModel() {
    private val mutableState = MutableStateFlow(TaskSidebarState())
    val state: StateFlow<TaskSidebarState> = mutableState.asStateFlow()
    private val refreshes = MutableStateFlow(0L)

    init {
        viewModelScope.launch {
            merge(repository.observe().map { Unit }, timeSignals, refreshes.map { Unit }).collectLatest { refreshNow() }
        }
    }

    fun bindNote(noteId: Long) {
        mutableState.update { it.copy(noteId = noteId, entries = emptyList(), loading = true, error = null, expandedTaskIds = emptySet()) }
        refresh()
    }
    fun setMode(mode: TaskSidebarMode) { mutableState.update { it.copy(mode = mode, entries = emptyList(), loading = true) }; refresh() }
    fun setIncludeCompleted(include: Boolean) { mutableState.update { it.copy(includeCompleted = include, entries = emptyList(), loading = true) }; refresh() }
    fun refresh() { refreshes.update { it + 1 } }
    fun setExpanded(taskId: String, expanded: Boolean) {
        mutableState.update { it.copy(expandedTaskIds = if (expanded) it.expandedTaskIds + taskId else it.expandedTaskIds - taskId, loading = true) }
        refresh()
    }
    fun dismissError() { mutableState.update { it.copy(error = null) } }
    suspend fun identityOf(noteId: Long): ObjectIdentity? = noteIdentity(noteId)

    private suspend fun refreshNow() {
        val request = mutableState.value
        val generation = refreshes.value
        val note = request.noteId ?: return
        mutableState.update { it.copy(loading = true) }
        try {
            val snapshot = repository.snapshot()
            val target = noteIdentity(note)
            val refs = target?.let { reverseQuery.referencesTo(it) }.orEmpty()
                .filter { !it.invalidated && it.source.kind == ObjectKinds.TASK }
            val roles = refs.groupBy { it.source.id }.mapValues { (_, list) -> list.map { it.role }.toSet() }
            val remaining = request.mode == TaskSidebarMode.REMAINING
            val visibleTasks = TaskProjection(repository.time).filterTasks(snapshot, snapshot.roles.globalBoardId,
                TaskFilter(completed = if (remaining || !request.includeCompleted) false else null))
                .filter { remaining || it.id in roles }
            val materialsBySource = snapshot.references.filter { it.role == TaskLinkRoles.MATERIAL }
                .groupBy { it.source }
            val tagsByTask = snapshot.assignments.groupBy { it.taskId }
            val boardsByTask = snapshot.memberships.groupBy { it.taskId }
            val entries = visibleTasks.map { task ->
                val id = task.id
                val completed = snapshot.isCompleted(id)
                val otherRefs = materialsBySource[ObjectIdentity(ObjectKinds.TASK, id)].orEmpty()
                    .filter { it.target != target }
                    .distinctBy { it.target }
                val other = if (id in request.expandedTaskIds) otherRefs.map { ref -> TaskSidebarTarget(ref, targets.resolve(ref)) } else emptyList()
                TaskSidebarEntry(task, completed, tagsByTask[id].orEmpty().mapNotNull { snapshot.tags[it.tagId] }.distinctBy { it.id },
                    boardsByTask[id].orEmpty().mapNotNull { snapshot.boards[it.boardId] }.distinctBy { it.id },
                    roles[id].orEmpty(), other, otherRefs.size)
            }.sortedWith(compareBy<TaskSidebarEntry> { it.task.dueAtUtcMillis ?: Long.MAX_VALUE }
                .thenBy(NaturalNameOrder) { it.task.title }.thenBy { it.task.id })
            currentCoroutineContext().ensureActive()
            if (refreshes.value == generation && mutableState.value.noteId == note && mutableState.value.mode == request.mode && mutableState.value.includeCompleted == request.includeCompleted)
                // A successful refresh must not silently dismiss an action failure.
                mutableState.update { it.copy(entries = entries, loading = false) }
        } catch (cancel: CancellationException) { throw cancel }
        catch (failure: Exception) {
            if (refreshes.value == generation && mutableState.value.noteId == note) mutableState.update { it.copy(loading = false, error = failure.message ?: "Unable to load tasks") }
        }
    }
    fun complete(id: String) = mutate(id) { repository.complete(id) }
    fun reopen(id: String) = mutate(id) { repository.reopen(id) }
    private fun mutate(id: String, action: suspend () -> Unit) {
        if (id in mutableState.value.busy) return
        viewModelScope.launch {
        mutableState.update { it.copy(busy = it.busy + id, error = null) }
        try { action() } catch (failure: Throwable) { if (failure is CancellationException) throw failure; mutableState.update { it.copy(error = failure.message ?: "Unable to update task") } }
        finally { mutableState.update { it.copy(busy = it.busy - id) }; refresh() }
    } }
}
