// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.lavacrafter.notes.tasks.*
import com.lavacrafter.notes.tasks.domain.*

/** Board-local geometry only. Preview is ephemeral; finish returns one identity-based command. */
internal class TaskDragController {
    data class CardKey(val column: String, val task: String)
    data class Drag(val taskId: String, val source: String, val origin: Offset, val pointer: Offset,
        val baseline: TaskBrowserState, val capturedTime: TaskTime, val moved: Boolean = false)
    var active by mutableStateOf<Drag?>(null)
        private set
    var landing by mutableStateOf<TaskDrop?>(null)
        private set
    var cancelBounds by mutableStateOf(Rect.Zero)
    val overCancel: Boolean get() = active?.let { cancelBounds.contains(it.pointer) } == true
    val canAutoScroll: Boolean get() = active?.moved == true && !overCancel
    var viewport: Rect = Rect.Zero
    val lists = mutableMapOf<String, LazyListState>()
    val columnBounds = mutableMapOf<String, Rect>()
    val listBounds = mutableMapOf<String, Rect>()
    val cardBounds = mutableMapOf<CardKey, Rect>()
    private var current = TaskBrowserState()
    private var time = TaskTime()

    fun update(state: TaskBrowserState, taskTime: TaskTime) {
        current = state; time = taskTime
        val drag = active ?: return
        val old = drag.baseline
        if (state.busy || state.view != old.view || state.session.boardId != old.session.boardId ||
            time.zone() != drag.capturedTime.zone() || (old.session.dateHighlight() == DateHighlight.Today && time.today() != drag.capturedTime.today()) ||
            state.board != old.board || state.session.search != old.session.search ||
            state.session.requiredTagIds != old.session.requiredTagIds || state.session.completed != old.session.completed ||
            state.session.highlight != old.session.highlight || state.snapshot?.columns != old.snapshot?.columns ||
            state.columns.firstOrNull { it.key == drag.source }?.tasks?.none { it.task.id == drag.taskId } != false) cancel()
    }

    fun start(taskId: String, column: String, pointer: Offset) {
        if (current.busy || current.view.mode != TaskViewMode.BOARD) return
        active = Drag(taskId, column, pointer, pointer, current, captureTaskTime(time))
        landing = null
    }
    fun visibleCard(key: CardKey): Boolean = lists[key.column]?.layoutInfo?.visibleItemsInfo
        ?.any { it.key == "${key.column}:${key.task}" } ?: true
    fun move(delta: Offset, slop: Float) {
        val drag = active ?: return
        if (time.zone() != drag.capturedTime.zone() || (drag.baseline.session.dateHighlight() == DateHighlight.Today && time.today() != drag.capturedTime.today())) { cancel(); return }
        val pointer = drag.pointer + delta
        active = drag.copy(pointer = pointer, moved = drag.moved || (pointer - drag.origin).getDistance() >= slop)
        refreshLanding()
    }
    fun refreshLanding() {
        val drag = active ?: return
        if (overCancel || !drag.moved || !viewport.contains(drag.pointer)) { landing = null; return }
        val column = current.columns.firstOrNull { columnBounds[it.key]?.contains(drag.pointer) == true }
        if (column == null) { landing = null; return }
        val cards = column.tasks.filter { it.task.id != drag.taskId }
        val measured = cards.mapNotNull { item -> val key = CardKey(column.key, item.task.id)
            cardBounds[key]?.takeIf { visibleCard(key) }?.let { item to it } }
            .filter { (_, bounds) -> bounds.overlaps(listBounds[column.key] ?: columnBounds.getValue(column.key)) }.sortedBy { it.second.top }
        var before = measured.firstOrNull { drag.pointer.y < it.second.center.y }?.first?.task?.id
            ?: measured.lastOrNull()?.let { (item, _) -> cards.getOrNull(cards.indexOf(item) + 1)?.task?.id }
        // A position over another highlight partition is not a date-changing gesture.
        val hovered = measured.firstOrNull { it.second.contains(drag.pointer) }?.first
        val highlighted = destinationHighlighted(current, drag.taskId, column, time)
        if (current.board?.sort == TaskSort.MANUAL && current.highlighting && hovered != null && hovered.highlighted != highlighted) { landing = null; return }
        if (current.highlighting && column.tasks.firstOrNull { it.task.id == before }?.highlighted?.let { it != highlighted } == true) before = null
        landing = taskDropCommand(drag.baseline, drag.taskId, drag.source, column.key, before, drag.capturedTime)
    }
    fun finish(): TaskDrop? {
        refreshLanding()
        val result = landing.takeIf { active?.moved == true }
        cancel()
        return result
    }
    fun cancel() { active = null; landing = null }
}

internal fun captureTaskTime(time: TaskTime): TaskTime {
    val zone = time.zone()
    return TaskTime(java.time.Clock.fixed(java.time.Instant.ofEpochMilli(time.now()), java.time.ZoneOffset.UTC)) { zone }
}

internal fun destinationHighlighted(state: TaskBrowserState, taskId: String, column: ProjectedColumn, time: TaskTime): Boolean {
    if (!state.highlighting) return false
    if (state.board?.activeScope == TaskScopes.DATES) return column.highlighted
    val date = when (val highlight = state.session.dateHighlight()) {
        DateHighlight.None -> return false
        DateHighlight.Today -> time.today()
        is DateHighlight.Selected -> highlight.date
    }
    return state.snapshot?.tasks?.get(taskId)?.dueAtUtcMillis?.let(time::dateOf) == date
}

/** Used by gestures and the non-drag move menu, including identical partition/sort rules. */
internal fun taskDropCommand(state: TaskBrowserState, taskId: String, source: String, target: String,
    before: String?, time: TaskTime): TaskDrop? {
    val board = state.board ?: return null
    if (state.view.mode != TaskViewMode.BOARD || state.busy) return null
    if (state.columns.firstOrNull { it.key == source }?.tasks?.none { it.task.id == taskId } != false) return null
    val column = state.columns.firstOrNull { it.key == target } ?: return null
    if (source == target && board.sort != TaskSort.MANUAL) return null
    if (before == taskId) return null
    if (board.sort == TaskSort.MANUAL && before != null) {
        val neighbour = column.tasks.firstOrNull { it.task.id == before } ?: return null
        if (state.highlighting && neighbour.highlighted != destinationHighlighted(state, taskId, column, time)) return null
    }
    val highlight = state.session.dateHighlight()
    return TaskDrop(taskId, board.id, board.activeScope, source, target,
        before.takeIf { board.sort == TaskSort.MANUAL }, highlight,
        TaskFilter(state.session.search, state.session.requiredTagIds, state.session.completed), board.sort,
        state.snapshot?.columns?.filter { it.boardId == board.id && TaskScopes.tags(it.groupId) == board.activeScope }?.toSet(),
        when (highlight) { DateHighlight.None -> null; DateHighlight.Today -> time.today(); is DateHighlight.Selected -> highlight.date },
        time.zone().id)
}

/** Pixels/second; frame duration is supplied by the UI so speed is refresh-rate independent. */
internal fun taskEdgeVelocity(position: Float, start: Float, end: Float, edge: Float, maxSpeed: Float): Float {
    if (end <= start || position < start || position > end) return 0f
    val band = edge.coerceAtMost((end - start) / 2)
    return when {
        position < start + band -> -maxSpeed * ((start + band - position) / band)
        position > end - band -> maxSpeed * ((position - end + band) / band)
        else -> 0f
    }
}
