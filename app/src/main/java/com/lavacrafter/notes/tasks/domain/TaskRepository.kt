// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.domain

import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.editor.*
import java.time.LocalDate
import java.util.Locale
import java.util.UUID

/** All task writes enter one transaction. UI projections and drafts never write through this boundary. */
class TaskRepository(
    private val store: TaskStore,
    val time: TaskTime = TaskTime(),
    private val targets: TargetResolvers,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    val linkPolicy: TaskLinkPolicy = TaskLinkPolicy.library(),
) : ReverseReferenceQuery, TargetLifecycle {
    suspend fun snapshot() = store.snapshot()
    fun observe() = store.observe()
    suspend fun project(boardId: String, filter: TaskFilter = TaskFilter(), highlight: DateHighlight = DateHighlight.None) =
        TaskProjection(time).board(snapshot(), boardId, filter, highlight)

    private suspend fun <T> write(block: suspend Mutation.() -> T): T = store.transaction { before ->
        val mutation = Mutation(before, time.now())
        val result = mutation.block()
        val after = mutation.state
        validate(after)
        after to result
    }

    suspend fun create(input: NewTask, boardId: String? = null, columnKey: String? = null): String = write {
        createTask(input, boardId, columnKey)
    }

    private suspend fun Mutation.createTask(input: NewTask, boardId: String?, columnKey: String?, id: String = newId()): String {
        val board = board(boardId ?: state.roles.globalBoardId)
        require(id !in state.tasks)
        val task = TaskRecord(id, title(input.title), now, now, input.description, TextFormat.MARKDOWN,
            input.materials, input.materialsFormat, input.dueAtUtcMillis, input.dueDateOnly && input.dueAtUtcMillis != null,
            materialsEnabled = input.materialsEnabled)
        state = state.copy(tasks = state.tasks + (id to task))
        addMember(id, state.roles.globalBoardId)
        addMember(id, board.id)
        addTag(id, state.roles.defaultTagId)
        // A supplied single-select group must be unambiguous; don't depend on Set iteration order.
        checkSelection(input.tagIds)
        input.tagIds.forEach { addTag(id, it) }
        val column = columnKey ?: availableDefaultColumn(board)
        if (column != null) applyColumn(id, board, column)
        replaceLinks(id, input.links)
        appendInProjectedColumns(id, board)
        if (board.id != state.roles.globalBoardId) appendInProjectedColumns(id, board(state.roles.globalBoardId))
        return id
    }

    suspend fun editorSeed(boardId: String? = null, columnKey: String? = null): TaskEditValues {
        val snapshot = store.snapshot()
        val preview = Mutation(snapshot, time.now())
        val (board, column) = snapshot.editorPlace(boardId, columnKey)
        val id = preview.createTask(NewTask("Editor seed"), board, column)
        return TaskEditValues.from(preview.state, id).copy(title = "")
    }

    /** One transaction reads the latest record, checks conflicts, and commits only user-edited fields. */
    suspend fun saveEditor(session: TaskEditorSession): EditorCommit = write {
        val input = session.value
        val normalizedDue = if (input.dueDateInput != null || input.dueTimeInput != null) {
            val date = input.dueDateInput.orEmpty().trim()
            val clock = input.dueTimeInput.orEmpty().trim()
            if (date.isEmpty()) {
                require(clock.isEmpty()) { "Enter a date before a time" }
                input.copy(dueAtUtcMillis = null, dueDateOnly = false)
            } else {
                val localTime = clock.takeIf { it.isNotEmpty() }?.let(java.time.LocalTime::parse)
                input.copy(dueAtUtcMillis = time.input(LocalDate.parse(date), localTime), dueDateOnly = localTime == null)
            }
        } else input
        val draft = normalizedDue.copy(title = title(input.title), descriptionFormat = TextFormat.MARKDOWN, dueDateInput = null, dueTimeInput = null,
            reminders = EditorReminder.normalized(input.reminders))
        val id = session.taskId ?: session.creationId
        val existing = state.tasks[id]
        if (session.baseline == null && existing != null) {
            // A crash between Room commit and draft-file cleanup must not create a second task.
            if (existing.deletedAtUtcMillis != null) return@write EditorCommit.Conflict(setOf("deleted"))
            val current = TaskEditValues.from(state, id)
            fun semantic(value: TaskEditValues) = value.copy(links = value.links.map { it.copy(id = null) }
                .sortedWith(compareBy({ it.role }, { it.target.kind }, { it.target.id })))
            // What it was created with if tags were gone already, or what is left if they went since.
            val created = listOf(usableTags(draft.tagIds, null, session.hasStatus), draft.tagIds.filterTo(linkedSetOf()) { it in state.tags })
            return@write if (created.any { semantic(current) == semantic(draft.copy(tagIds = it)) }) EditorCommit.Saved(id, current)
                else EditorCommit.Conflict(setOf("creation"))
        }
        if (session.baseline != null && (existing == null || existing.deletedAtUtcMillis != null))
            return@write EditorCommit.Conflict(setOf(if (existing == null) "missing" else "deleted"))
        val desired = if (session.baseline != null) {
            val merged = TaskEditorMerge.merge(session.baseline, draft, TaskEditValues.from(state, id), state)
            if (merged.conflicts.isNotEmpty()) return@write EditorCommit.Conflict(merged.conflicts)
            merged.value
        } else draft
        val (boardId, columnKey) = state.editorPlace(session.boardId, session.columnKey)
        val tagIds = usableTags(desired.tagIds, id.takeIf { session.baseline != null }, session.hasStatus)
        checkSelection(tagIds)
        if (session.baseline == null) {
            // Column/default initialization occurs first; the explicit form values, including an empty status, win.
            createTask(NewTask(desired.title), boardId, columnKey, id)
        }
        val task = active(id)
        put(task.copy(title = desired.title, description = desired.description, descriptionFormat = TextFormat.MARKDOWN,
            materials = desired.materials, materialsFormat = desired.materialsFormat, materialsEnabled = desired.materialsEnabled,
            dueAtUtcMillis = desired.dueAtUtcMillis, dueDateOnly = desired.dueDateOnly && desired.dueAtUtcMillis != null,
            dueReminderLeadMinutes = desired.dueReminderLeadMinutes))
        replaceReminders(id, desired.reminders)
        val beforeTags = state.tagsFor(id).map { it.id }.toSet()
        // Add single-select tags before removal so completion retains the previous status correctly.
        (tagIds - beforeTags).forEach { addTag(id, it) }
        (beforeTags - tagIds).forEach { removeTag(id, it) }
        val reconnects = desired.links.filter { it.id == null && !it.invalidated }
        val oldPlaceholders = state.references.filter { old -> old.source == source(id) && old.invalidated &&
            reconnects.any { it.target == old.target && it.role == old.role } }.toSet()
        state = state.copy(references = state.references - oldPlaceholders)
        replaceLinks(id, desired.links.map { TaskLinkInput(it.target, it.role) })
        if (session.baseline == null) {
            appendInProjectedColumns(id, board(boardId ?: state.roles.globalBoardId))
            if (boardId != null && boardId != state.roles.globalBoardId) appendInProjectedColumns(id, board(state.roles.globalBoardId))
        }
        EditorCommit.Saved(id, TaskEditValues.from(state, id))
    }

    /**
     * A draft can be older than a sync that deleted a tag, gave it another ID or turned it off. Such a tag is left out; one
     * turned off only for a new task ([taskId] null), since for another the user sees what is refused. If that was the
     * status, the task keeps the one it has, and a new one gets the default.
     */
    private fun Mutation.usableTags(tagIds: Set<String>, taskId: String?, hasStatus: Boolean?): Set<String> {
        val assigned = if (taskId != null) state.tagsFor(taskId) else emptyList()
        val usable = tagIds.filterTo(linkedSetOf()) { id -> state.tags[id]?.let { it.enabled || taskId != null } == true }
        fun isStatus(id: String) = state.tags[id]?.groupId == state.roles.statusGroupId
        val lostStatus = (tagIds - usable).any { if (it in state.tags) isStatus(it) else hasStatus != false }
        if (lostStatus && usable.none(::isStatus)) {
            if (taskId == null) usable += state.roles.defaultTagId else usable += assigned.filter { isStatus(it.id) }.map { it.id }
        }
        return usable
    }

    suspend fun copy(taskId: String, boardId: String, columnKey: String? = null): String {
        // The original is read inside the same transaction as the new task.
        return write {
            val original = active(taskId)
            val board = board(boardId)
            val id = newId()
            require(id !in state.tasks)
            val copy = original.copy(id = id, title = original.title + " 副本", createdAtUtcMillis = now,
                updatedAtUtcMillis = now, hasCompletionHistory = false, previousStatusTagId = null)
            state = state.copy(tasks = state.tasks + (id to copy))
            addMember(id, state.roles.globalBoardId)
            addMember(id, boardId)
            addTag(id, state.roles.defaultTagId)
            state.tagsFor(taskId).filter { it.groupId != state.roles.statusGroupId && it.enabled }.forEach { addTag(id, it.id) }
            // Copy existing disabled non-state associations too, without treating them as a new assignment.
            state = state.copy(assignments = state.assignments + state.tagsFor(taskId)
                .filter { it.groupId != state.roles.statusGroupId && !it.enabled }.map { TaskTagAssignment(id, it.id) })
            val links = state.references.filter { it.source == source(taskId) }.map { it.copy(id = newId(), source = source(id)) }
            state = state.copy(references = state.references + links)
            val column = columnKey ?: availableDefaultColumn(board)
            if (column != null) applyColumn(id, board, column)
            appendInProjectedColumns(id, board)
            if (boardId != state.roles.globalBoardId) appendInProjectedColumns(id, board(state.roles.globalBoardId))
            id
        }
    }

    suspend fun updateContent(taskId: String, content: TaskContent) = write {
        val task = active(taskId)
        put(task.copy(title = title(content.title), description = content.description, descriptionFormat = TextFormat.MARKDOWN,
            materials = content.materials, materialsFormat = content.materialsFormat, materialsEnabled = content.materialsEnabled))
    }

    suspend fun setLinks(taskId: String, links: List<TaskLinkInput>) = write { active(taskId); replaceLinks(taskId, links) }
    suspend fun reconnectLink(taskId: String, referenceId: String, target: ObjectIdentity) = write {
        active(taskId)
        val old = requireNotNull(state.references.firstOrNull { it.id == referenceId && it.source == source(taskId) })
        require(targets.resolve(target).availability == TargetAvailability.ACTIVE)
        val inputs = state.references.filter { it.source == source(taskId) }.map {
            TaskLinkInput(if (it.id == referenceId) target else it.target, it.role)
        }
        state = state.copy(references = state.references - old)
        replaceLinks(taskId, inputs)
    }
    override suspend fun referencesTo(target: ObjectIdentity): List<ObjectReference> = snapshot().references
        .filter { it.target == target }.sortedBy { it.id }
    override suspend fun invalidate(target: ObjectIdentity) = write {
        val changed = state.references.filter { it.target == target && !it.invalidated }
        state = state.copy(references = state.references - changed.toSet() + changed.map { it.copy(invalidated = true) })
    }

    suspend fun batch(taskIds: Set<String>, operations: List<TaskBatchOperation>) = write {
        taskIds.forEach { active(it) } // Validate whole selection before any mutation.
        operations.forEach { operation -> taskIds.forEach { id ->
            active(id)
            when (operation) {
                is TaskBatchOperation.SetGroupTags -> {
                    val group = group(operation.groupId)
                    require(operation.tagIds.all { tag(it).groupId == group.id })
                    checkSelection(operation.tagIds)
                    if (group.selection == TagSelection.SINGLE && operation.tagIds.isNotEmpty()) {
                        // Let addTag remove the old status AFTER capturing completion history.
                        addTag(id, operation.tagIds.single())
                    } else {
                        clearGroup(id, group.id)
                        operation.tagIds.forEach { addTag(id, it) }
                    }
                }
                is TaskBatchOperation.AddTags -> { checkSelection(operation.tagIds); operation.tagIds.forEach { addTag(id, it) } }
                is TaskBatchOperation.RemoveTags -> operation.tagIds.forEach { tagId -> tag(tagId); removeTag(id, tagId) }
                is TaskBatchOperation.SetDue -> put(active(id).copy(dueAtUtcMillis = operation.utcMillis, dueDateOnly = operation.dateOnly && operation.utcMillis != null))
                is TaskBatchOperation.AddToBoard -> addMember(id, operation.boardId)
                is TaskBatchOperation.RemoveFromBoard -> removeMember(id, operation.boardId)
                is TaskBatchOperation.TransferBoard -> { addMember(id, operation.toBoardId); removeMember(id, operation.fromBoardId) }
                TaskBatchOperation.Complete -> addTag(id, state.roles.completedTagId)
                TaskBatchOperation.Reopen -> reopen(id)
                TaskBatchOperation.Delete -> put(active(id).copy(deletedAtUtcMillis = now))
            }
        } }
    }
    suspend fun complete(taskId: String) = batch(setOf(taskId), listOf(TaskBatchOperation.Complete))
    suspend fun reopen(taskId: String) = batch(setOf(taskId), listOf(TaskBatchOperation.Reopen))
    suspend fun delete(taskIds: Set<String>) = batch(taskIds, listOf(TaskBatchOperation.Delete))
    suspend fun restore(taskIds: Set<String>) = write {
        taskIds.forEach { id ->
            val task = state.tasks[id] ?: error("Unknown task")
            require(task.deletedAtUtcMillis != null)
            put(task.copy(deletedAtUtcMillis = null))
            addMember(id, state.roles.globalBoardId)
        }
    }
    suspend fun permanentlyDelete(taskIds: Set<String>) = write { removeTrashed(taskIds) }
    /** Permanently deletes tasks trashed at or before [cutoffUtcMillis]; returns how many were removed. */
    suspend fun purgeTrashedBefore(cutoffUtcMillis: Long): Int {
        fun expired(tasks: Collection<TaskRecord>) = tasks.filter { it.deletedAtUtcMillis != null && it.deletedAtUtcMillis <= cutoffUtcMillis }.map { it.id }.toSet()
        // The common startup case has nothing to remove; don't run a validating write transaction for it.
        if (expired(snapshot().tasks.values).isEmpty()) return 0
        return write {
            val ids = expired(state.tasks.values)
            removeTrashed(ids)
            ids.size
        }
    }
    private fun Mutation.removeTrashed(taskIds: Set<String>) {
        taskIds.forEach { require(state.tasks[it]?.deletedAtUtcMillis != null) }
        state = state.copy(tasks = state.tasks - taskIds,
            assignments = state.assignments.filterNot { it.taskId in taskIds }.toSet(),
            memberships = state.memberships.filterNot { it.taskId in taskIds }.toSet(),
            orders = state.orders.filterNot { it.taskId in taskIds }.toSet(),
            references = state.references.filterNot { it.source.kind == ObjectKinds.TASK && it.source.id in taskIds }.toSet(),
            reminders = state.reminders.filterValues { it.taskId !in taskIds })
    }

    private fun Mutation.replaceReminders(taskId: String, reminders: List<EditorReminder>) {
        val kept = state.reminders.filterValues { it.taskId != taskId }
        val added = reminders.associate { it.id to TaskReminder(it.id, taskId, it.atUtcMillis, it.message) }
        require(added.size == reminders.size && added.keys.none { it in kept }) { "Reminder IDs must be unique" }
        if (kept + added != state.reminders) {
            state = state.copy(reminders = kept + added)
            touch(taskId)
        }
    }

    suspend fun createGroup(name: String, selection: TagSelection): String = write {
        val id = newId(); require(id !in state.groups)
        state = state.copy(groups = state.groups + (id to TagGroup(id, title(name), selection, positionAfter(state.groups.values.map { it.position }))))
        id
    }
    suspend fun renameGroup(groupId: String, name: String) = write {
        state = state.copy(groups = state.groups + (groupId to group(groupId).copy(name = title(name))))
    }
    suspend fun deleteGroup(groupId: String) = write {
        group(groupId)
        require(groupId != state.roles.statusGroupId) { "Status group cannot be deleted" }
        require(state.boards.values.none { it.activeScope == TaskScopes.tags(groupId) }) { "Reclassify boards first" }
        state.tags.values.filter { it.groupId == groupId }.map { it.id }.forEach { deleteTag(it) }
        state = state.copy(groups = state.groups - groupId,
            configurations = state.configurations.filterNot { it.scope == TaskScopes.tags(groupId) }.toSet(),
            orders = state.orders.filterNot { it.scope == TaskScopes.tags(groupId) }.toSet())
    }
    suspend fun createTag(groupId: String, name: String, color: String? = null): String = write {
        group(groupId)
        val id = newId(); require(id !in state.tags)
        state = state.copy(tags = state.tags + (id to TaskTag(id, groupId, title(name), color = color, position = positionAfter(state.tags.values.map { it.position }))))
        id
    }
    suspend fun updateTag(tagId: String, name: String, enabled: Boolean, color: String? = null) = write {
        val tag = tag(tagId)
        if (!enabled) protectRole(tagId)
        state = state.copy(tags = state.tags + (tagId to tag.copy(name = title(name), enabled = enabled, color = color)))
    }
    suspend fun deleteTag(tagId: String) = write { deleteTag(tagId) }

    /** Role replacements and protected deletion/disable can be committed together, without an unsafe intermediate state. */
    suspend fun replaceRoles(completedTagId: String, defaultTagId: String, deleteTagIds: Set<String> = emptySet(), disableTagIds: Set<String> = emptySet()) = write {
        val completed = tag(completedTagId); val default = tag(defaultTagId)
        require(listOf(completed, default).all { it.enabled && it.groupId == state.roles.statusGroupId })
        val old = state.roles.completedTagId
        val completedIds = state.assignments.filter { it.tagId == old }.map { it.taskId }
        state = state.copy(roles = state.roles.copy(completedTagId = completedTagId, defaultTagId = defaultTagId))
        if (old != completedTagId) completedIds.forEach { id ->
            val others = state.assignments.filter { it.taskId == id && state.tags[it.tagId]?.groupId == state.roles.statusGroupId }.toSet()
            state = state.copy(assignments = state.assignments - others + TaskTagAssignment(id, completedTagId))
        }
        deleteTagIds.forEach { deleteTag(it) }
        disableTagIds.forEach { id -> protectRole(id); state = state.copy(tags = state.tags + (id to tag(id).copy(enabled = false))) }
    }

    suspend fun createBoard(name: String, scope: String): String = write {
        checkScope(scope)
        val id = newId(); require(id !in state.boards)
        state = state.copy(boards = state.boards + (id to TaskBoard(id, title(name), scope)))
        ensureConfiguration(id, scope)
        id
    }
    suspend fun renameBoard(boardId: String, name: String) = write {
        state = state.copy(boards = state.boards + (boardId to board(boardId).copy(name = title(name))))
    }
    suspend fun deleteBoard(boardId: String) = write {
        board(boardId); require(boardId != state.roles.globalBoardId)
        state = state.copy(boards = state.boards - boardId,
            memberships = state.memberships.filterNot { it.boardId == boardId }.toSet(),
            configurations = state.configurations.filterNot { it.boardId == boardId }.toSet(),
            columns = state.columns.filterNot { it.boardId == boardId }.toSet(),
            orders = state.orders.filterNot { it.boardId == boardId }.toSet())
    }
    suspend fun classifyBoard(boardId: String, scope: String) = write {
        checkScope(scope)
        state = state.copy(boards = state.boards + (boardId to board(boardId).copy(activeScope = scope)))
        ensureConfiguration(boardId, scope)
    }
    suspend fun setSort(boardId: String, sort: TaskSort) = write {
        state = state.copy(boards = state.boards + (boardId to board(boardId).copy(sort = sort)))
    }
    suspend fun configureColumns(boardId: String, groupId: String, columns: List<Pair<String, String?>>, defaultColumnKey: String? = null) = write {
        board(boardId); group(groupId)
        require(columns.map { it.first }.distinct().size == columns.size)
        require(columns.all { tag(it.first).groupId == groupId })
        val scope = TaskScopes.tags(groupId)
        ensureConfiguration(boardId, scope)
        state = state.copy(columns = state.columns.filterNot { it.boardId == boardId && it.groupId == groupId }.toSet() +
            columns.mapIndexed { index, (id, name) -> TagColumn(boardId, groupId, id, name?.let(::title), index.toLong()) })
        setDefaultColumn(boardId, scope, defaultColumnKey)
    }
    suspend fun setDefaultColumn(boardId: String, scope: String, columnKey: String?) = write { setDefaultColumn(boardId, scope, columnKey) }

    suspend fun drop(drop: TaskDrop) = write {
        val board = board(drop.boardId)
        require(board.activeScope == drop.scope) { "Board classification changed" }
        require(drop.expectedSort == null || board.sort == drop.expectedSort) { "Board sorting changed" }
        require(drop.expectedColumns == null || state.columns.filter { it.boardId == board.id && TaskScopes.tags(it.groupId) == board.activeScope }.toSet() == drop.expectedColumns) { "Column configuration changed" }
        require(drop.expectedZoneId == null || time.zone().id == drop.expectedZoneId) { "Time zone changed" }
        require(drop.expectedHighlightDate == null || when (val highlight = drop.highlight) {
            DateHighlight.None -> null
            DateHighlight.Today -> time.today()
            is DateHighlight.Selected -> highlight.date
        } == drop.expectedHighlightDate) { "Highlighted date changed" }
        active(drop.taskId)
        val projection = TaskProjection(time)
        val before = projection.board(state, board.id, filter = drop.filter, highlight = drop.highlight)
        val sourceColumn = before.firstOrNull { it.key == drop.sourceColumn } ?: error("Source column is no longer visible")
        require(sourceColumn.tasks.any { it.task.id == drop.taskId })
        require(drop.sourceColumn != drop.targetColumn || board.sort == TaskSort.MANUAL) { "Automatic sort forbids same-column reorder" }
        if (drop.sourceColumn != drop.targetColumn) {
            val groupId = TaskScopes.group(board.activeScope)
            if (groupId != null) {
                if (drop.targetColumn == TaskScopes.FALLBACK) clearGroup(drop.taskId, groupId)
                else {
                    require(before.any { it.key == drop.targetColumn }) { "Target column is no longer visible" }
                    val targetId = drop.targetColumn.removePrefix("tag:")
                    require(tag(targetId).groupId == groupId)
                    // Capture the original single-select status before addTag replaces it.
                    addTag(drop.taskId, targetId)
                    if (drop.sourceColumn.startsWith("tag:")) removeTag(drop.taskId, drop.sourceColumn.removePrefix("tag:"))
                }
            } else applyColumn(drop.taskId, board, drop.targetColumn)
        }
        val projected = projection.board(state, board.id, highlight = drop.highlight)
        val target = projected.firstOrNull { it.key == drop.targetColumn } ?: error("Target column is no longer visible")
        require(target.tasks.any { it.task.id == drop.taskId })
        if (board.sort == TaskSort.MANUAL) {
            // A filtered-out neighbour is not a valid visual landing point. Reorder the full
            // column below, so hidden tasks keep their relative order and are never discarded.
            if (drop.beforeTaskId != null) require(projection.board(state, board.id, drop.filter, drop.highlight)
                .firstOrNull { it.key == drop.targetColumn }?.tasks?.any { it.task.id == drop.beforeTaskId } == true) { "Drop neighbour is no longer visible" }
            val highlighted = target.tasks.first { it.task.id == drop.taskId }.highlighted
            if (drop.beforeTaskId != null) {
                require(drop.beforeTaskId != drop.taskId)
                val neighbour = target.tasks.firstOrNull { it.task.id == drop.beforeTaskId } ?: error("Drop neighbour changed")
                require(drop.highlight == DateHighlight.None || neighbour.highlighted == highlighted) { "Cannot reorder across highlight partitions" }
            }
            val partition = target.tasks.filter { it.task.id != drop.taskId && (drop.highlight == DateHighlight.None || it.highlighted == highlighted) }.map { it.task.id }.toMutableList()
            val index = drop.beforeTaskId?.let { partition.indexOf(it).also { i -> require(i >= 0) } } ?: partition.size
            partition.add(index, drop.taskId)
            // Replace only this partition's slots in the underlying (non-highlighted) order.
            // Saving the visually highlighted order would accidentally persist the highlight itself.
            val ids = if (drop.highlight == DateHighlight.None) partition else {
                val baseline = projection.board(state, board.id).first { it.key == drop.targetColumn }.tasks.map { it.task.id }
                val queue = partition.iterator()
                baseline.map { if (it in partition) queue.next() else it }
            }
            reorder(board, drop.targetColumn, ids)
        }
    }

    private inner class Mutation(var state: TaskSnapshot, val now: Long) {
        fun active(id: String): TaskRecord = requireNotNull(state.tasks[id]).also { require(it.deletedAtUtcMillis == null) { "Task is in trash" } }
        fun board(id: String) = requireNotNull(state.boards[id]) { "Unknown board" }
        fun group(id: String) = requireNotNull(state.groups[id]) { "Unknown group" }
        fun tag(id: String) = requireNotNull(state.tags[id]) { "Unknown tag" }
        fun put(task: TaskRecord) {
            if (task != state.tasks[task.id]) state = state.copy(tasks = state.tasks + (task.id to task.copy(updatedAtUtcMillis = now)))
        }
        /**
         * For changes of the task itself. What happens to it because a tag, a role or a linked object changed is none: sync
         * lets the newer change of a task win, and would drop an edit made meanwhile on another device.
         */
        fun touch(id: String) { val task = state.tasks[id] ?: return; state = state.copy(tasks = state.tasks + (id to task.copy(updatedAtUtcMillis = now))) }
        fun addMember(id: String, boardId: String) { board(boardId); state = state.copy(memberships = state.memberships + BoardMembership(boardId, id)) }
        fun removeMember(id: String, boardId: String) {
            board(boardId); require(boardId != state.roles.globalBoardId) { "Global membership is automatic" }
            state = state.copy(memberships = state.memberships - BoardMembership(boardId, id))
        }
        fun checkSelection(ids: Set<String>) { ids.map(::tag).groupBy { it.groupId }.forEach { (id, tags) -> require(group(id).selection != TagSelection.SINGLE || tags.size <= 1) } }
        fun addTag(id: String, tagId: String) {
            val tag = tag(tagId); require(tag.enabled) { "Disabled tag cannot be assigned" }
            if (TaskTagAssignment(id, tagId) in state.assignments) return
            if (tagId == state.roles.completedTagId && !state.isCompleted(id)) {
                val previous = state.tagsFor(id).firstOrNull { it.groupId == state.roles.statusGroupId }?.id
                put(requireNotNull(state.tasks[id]).copy(hasCompletionHistory = true, previousStatusTagId = previous))
            }
            val removed = if (group(tag.groupId).selection == TagSelection.SINGLE) state.assignments.filter { it.taskId == id && state.tags[it.tagId]?.groupId == tag.groupId }.toSet() else emptySet()
            state = state.copy(assignments = state.assignments - removed + TaskTagAssignment(id, tagId))
            touch(id)
        }
        fun removeTag(id: String, tagId: String) {
            val assignment = TaskTagAssignment(id, tagId)
            if (assignment in state.assignments) { state = state.copy(assignments = state.assignments - assignment); touch(id) }
        }
        fun clearGroup(id: String, groupId: String) {
            group(groupId)
            state.tagsFor(id).filter { it.groupId == groupId }.forEach { removeTag(id, it.id) }
        }
        fun reopen(id: String) {
            if (!state.isCompleted(id)) return
            val task = active(id)
            clearGroup(id, state.roles.statusGroupId)
            val previous = task.previousStatusTagId?.let { state.tags[it] }?.takeIf { it.enabled && it.groupId == state.roles.statusGroupId && it.id != state.roles.completedTagId }
            when {
                previous != null -> addTag(id, previous.id)
                task.hasCompletionHistory && task.previousStatusTagId == null -> Unit
                else -> addTag(id, state.roles.defaultTagId)
            }
            put(active(id).copy(hasCompletionHistory = false, previousStatusTagId = null))
        }
        fun protectRole(id: String) { require(id != state.roles.defaultTagId && id != state.roles.completedTagId) { "Replace protected role before disabling/deleting tag" } }
        fun deleteTag(id: String) {
            tag(id); protectRole(id)
            state = state.copy(tags = state.tags - id,
                assignments = state.assignments.filterNot { it.tagId == id }.toSet(),
                columns = state.columns.filterNot { it.tagId == id }.toSet(),
                configurations = state.configurations.map { if (it.defaultColumnKey == TaskScopes.tag(id)) it.copy(defaultColumnKey = null) else it }.toSet(),
                orders = state.orders.filterNot { it.columnKey == TaskScopes.tag(id) }.toSet())
        }
        fun checkScope(scope: String) { if (scope != TaskScopes.DATES) group(requireNotNull(TaskScopes.group(scope))) }
        fun ensureConfiguration(boardId: String, scope: String) {
            if (state.configurations.any { it.boardId == boardId && it.scope == scope }) return
            val groupId = TaskScopes.group(scope)
            state = state.copy(configurations = state.configurations + BoardConfiguration(boardId, scope),
                columns = state.columns + if (groupId == null) emptySet() else state.tags.values.filter { it.groupId == groupId }
                    .mapIndexed { index, tag -> TagColumn(boardId, groupId, tag.id, null, index.toLong()) }.toSet())
        }
        fun setDefaultColumn(boardId: String, scope: String, key: String?) {
            board(boardId); checkScope(scope); ensureConfiguration(boardId, scope)
            if (key != null) validateColumn(boardId, scope, key, allowDisabled = true)
            state = state.copy(configurations = state.configurations.map { if (it.boardId == boardId && it.scope == scope) it.copy(defaultColumnKey = key) else it }.toSet())
        }
        fun validateColumn(boardId: String, scope: String, key: String, allowDisabled: Boolean = false) {
            if (scope == TaskScopes.DATES) {
                if (key != TaskScopes.UNDATED) { require(key.startsWith("date:")); LocalDate.parse(key.removePrefix("date:")) }
            } else if (key != TaskScopes.FALLBACK) {
                require(key.startsWith("tag:"))
                val tag = tag(key.removePrefix("tag:"))
                require(tag.groupId == TaskScopes.group(scope) && (allowDisabled || tag.enabled))
                require(state.columns.any { it.boardId == boardId && it.groupId == tag.groupId && it.tagId == tag.id })
            }
        }
        fun availableDefaultColumn(board: TaskBoard): String? {
            val key = state.configurations.firstOrNull { it.boardId == board.id && it.scope == board.activeScope }?.defaultColumnKey ?: return null
            // A hidden default column retains its preference for re-enabling, but cannot assign a disabled tag.
            return key.takeIf { runCatching { validateColumn(board.id, board.activeScope, it) }.isSuccess }
        }
        fun applyColumn(id: String, board: TaskBoard, key: String) {
            validateColumn(board.id, board.activeScope, key)
            if (board.activeScope == TaskScopes.DATES) {
                val task = active(id)
                if (key == TaskScopes.UNDATED) put(task.copy(dueAtUtcMillis = null, dueDateOnly = false))
                else put(task.copy(dueAtUtcMillis = time.moveDate(task, LocalDate.parse(key.removePrefix("date:"))), dueDateOnly = task.dueDateOnly || task.dueAtUtcMillis == null))
            } else if (key != TaskScopes.FALLBACK) addTag(id, key.removePrefix("tag:"))
        }
        suspend fun replaceLinks(id: String, links: List<TaskLinkInput>) {
            require(links.distinct().size == links.size)
            linkPolicy.validate(links)
            val old = state.references.filter { it.source == source(id) }.toSet()
            links.forEach { link ->
                // Existing placeholders survive unrelated edits; only a new/reconnected identity must be active.
                if (old.none { it.target == link.target && it.role == link.role })
                    require(targets.resolve(link.target).availability == TargetAvailability.ACTIVE) { "Target is unavailable" }
            }
            val replacement = links.map { input -> old.firstOrNull { it.target == input.target && it.role == input.role }
                ?: ObjectReference(newId(), source(id), input.target, input.role) }.toSet()
            if (old != replacement) { state = state.copy(references = state.references - old + replacement); touch(id) }
        }
        fun appendInProjectedColumns(id: String, board: TaskBoard) {
            // Projection's missing-order fallback is deterministic; record explicit bottom position for each match.
            val manual = state.copy(boards = state.boards + (board.id to board.copy(sort = TaskSort.MANUAL)))
            TaskProjection(time).board(manual, board.id).filter { col -> col.tasks.any { it.task.id == id } }.forEach { col ->
                val ids = col.tasks.map { it.task.id }.filterNot { it == id } + id
                reorder(board, col.key, ids)
            }
        }
        fun reorder(board: TaskBoard, key: String, ids: List<String>) {
            val old = state.orders.filter { it.boardId == board.id && it.scope == board.activeScope && it.columnKey == key && it.taskId in ids }.toSet()
            state = state.copy(orders = state.orders - old + ids.distinct().mapIndexed { index, id -> TaskOrder(board.id, board.activeScope, key, id, index.toLong()) })
        }
    }

    companion object {
        private fun title(value: String) = value.trim().also { require(it.isNotEmpty()) { "Name/title is required" } }
        private fun source(id: String) = ObjectIdentity(ObjectKinds.TASK, id)
        fun validate(state: TaskSnapshot) {
            fun canonical(name: String) = title(name).lowercase(Locale.ROOT)
            require(state.groups.values.map { canonical(it.name) }.distinct().size == state.groups.size) { "Group names must be unique" }
            require(state.tags.values.map { it.groupId to canonical(it.name) }.distinct().size == state.tags.size) { "Tag names must be unique in group" }
            val roles = state.roles
            require(state.groups[roles.statusGroupId]?.selection == TagSelection.SINGLE)
            require(listOf(roles.completedTagId, roles.defaultTagId).all { state.tags[it]?.let { tag -> tag.enabled && tag.groupId == roles.statusGroupId } == true })
            require(roles.globalBoardId in state.boards)
            require(state.tasks.values.all { it.title.isNotBlank() && (!it.dueDateOnly || it.dueAtUtcMillis != null) })
            require(state.tags.values.all { it.groupId in state.groups })
            require(state.assignments.all { it.taskId in state.tasks && it.tagId in state.tags })
            state.assignments.groupBy { it.taskId to state.tags.getValue(it.tagId).groupId }.forEach { (key, tags) ->
                require(state.groups.getValue(key.second).selection != TagSelection.SINGLE || tags.size <= 1)
            }
            require(state.memberships.all { it.taskId in state.tasks && it.boardId in state.boards })
            require(state.tasks.keys.all { BoardMembership(roles.globalBoardId, it) in state.memberships })
            require(state.configurations.map { it.boardId to it.scope }.distinct().size == state.configurations.size)
            require(state.boards.values.all { board -> state.configurations.any { it.boardId == board.id && it.scope == board.activeScope } })
            require(state.configurations.all { it.boardId in state.boards && (it.scope == TaskScopes.DATES || TaskScopes.group(it.scope) in state.groups) })
            require(state.columns.all { it.boardId in state.boards && state.tags[it.tagId]?.groupId == it.groupId })
            require(state.columns.map { Triple(it.boardId, it.groupId, it.tagId) }.distinct().size == state.columns.size)
            require(state.orders.all { it.boardId in state.boards && it.taskId in state.tasks })
            require(state.orders.map { listOf(it.boardId, it.scope, it.columnKey, it.taskId) }.distinct().size == state.orders.size)
            require(state.references.all { it.source.kind == ObjectKinds.TASK && it.source.id in state.tasks })
            require(state.references.map { it.id }.distinct().size == state.references.size)
            require(state.tasks.values.all { task -> task.dueReminderLeadMinutes.let { it == null || it == DueReminder.OFF || DueReminder.isValidLead(it) } }) {
                "Invalid due reminder lead"
            }
            require(state.reminders.all { (id, reminder) -> id == reminder.id && id.isNotBlank() && reminder.taskId in state.tasks &&
                reminder.message.length <= TaskReminder.MAX_MESSAGE_LENGTH }) { "Invalid task reminder" }
        }
    }
}
