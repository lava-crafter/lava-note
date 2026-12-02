// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.tasks.*
import com.lavacrafter.notes.tasks.domain.*
import kotlin.math.roundToInt

@Composable
internal fun TaskBoard(state: TaskBrowserState, controller: TaskDragController, columns: List<ProjectedColumn>, cardWidth: Dp,
    time: TaskTime, enabled: Boolean, onNew: (String) -> Unit, onDrop: (TaskDrop) -> Unit, contentBottom: Dp,
    modifier: Modifier = Modifier, card: @Composable (String, ProjectedTask, Modifier) -> Unit) {
    val row = rememberLazyListState()
    val slop = LocalViewConfiguration.current.touchSlop
    val density = LocalDensity.current
    val edge = with(density) { 56.dp.toPx() }
    val speed = with(density) { 700.dp.toPx() }
    var root by remember { mutableStateOf(Rect.Zero) }
    var previewSize by remember { mutableStateOf(IntSize.Zero) }
    val latestDrop by rememberUpdatedState(onDrop)
    SideEffect { controller.update(state, time); if (!enabled) controller.cancel() }
    DisposableEffect(controller) { onDispose { controller.cancel() } }
    BackHandler(controller.active != null) { controller.cancel() }
    LaunchedEffect(controller.active != null) {
        if (controller.active == null) return@LaunchedEffect
        var previous = withFrameNanos { it }
        while (controller.active != null) {
            val now = withFrameNanos { it }
            val seconds = ((now - previous) / 1_000_000_000f).coerceAtMost(.05f)
            previous = now
            val drag = controller.active ?: break
            if (!controller.canAutoScroll) continue
            val pointer = drag.pointer
            val viewport = controller.viewport
            if (viewport.contains(pointer)) {
                row.scrollBy(taskEdgeVelocity(pointer.x, viewport.left, viewport.right, edge, speed) * seconds)
                val column = controller.columnBounds.entries.firstOrNull { it.value.contains(pointer) }
                if (column != null) controller.listBounds[column.key]?.let { listBounds ->
                    controller.lists[column.key]?.scrollBy(taskEdgeVelocity(pointer.y.coerceIn(listBounds.top, listBounds.bottom),
                        listBounds.top, listBounds.bottom, edge, speed) * seconds)
                }
            }
            controller.refreshLanding()
        }
    }
    Box(modifier.onGloballyPositioned { root = it.boundsInRoot() }
        .pointerInput(controller, enabled) {
            if (enabled) awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                val pointer = root.topLeft + held.position
                if (!controller.viewport.contains(pointer)) return@awaitEachGesture
                val key = controller.cardBounds.entries.firstOrNull { (key, bounds) ->
                    controller.visibleCard(key) && bounds.contains(pointer) && controller.listBounds[key.column]?.contains(pointer) == true
                }?.key ?: return@awaitEachGesture
                controller.start(key.task, key.column, pointer)
                try {
                    // The root remains mounted even when edge scrolling disposes the source card.
                    // After long-press admission consume in Initial, before nested lists claim
                    // the next move in Main. Ordinary scrolling before admission is untouched.
                    while (controller.active != null) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (event.changes.count { it.pressed } > 1) break
                        val delta = change.positionChange()
                        val cancelled = change.isConsumed
                        change.consume()
                        if (cancelled) break
                        if (!change.pressed) {
                            controller.move(delta, slop)
                            controller.finish()?.let(latestDrop)
                            break
                        }
                        controller.move(delta, slop)
                    }
                } finally { controller.cancel() }
            }
        }) {
        LazyRow(Modifier.fillMaxSize().testTag("task-columns").onGloballyPositioned { controller.viewport = it.boundsInRoot() },
            state = row, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(columns, key = { it.key }) { column ->
                val list = rememberLazyListState()
                DisposableEffect(column.key, list) {
                    controller.lists[column.key] = list
                    onDispose { controller.lists.remove(column.key); controller.columnBounds.remove(column.key); controller.listBounds.remove(column.key) }
                }
                val targeted = controller.landing?.targetColumn == column.key
                Column(Modifier.width(cardWidth).fillMaxHeight().onGloballyPositioned { controller.columnBounds[column.key] = it.boundsInRoot() }
                    .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
                    .then(if (targeted) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp)) else Modifier)
                    .padding(10.dp).testTag("task-column-${column.key}")) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(taskColumnTitle(column), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                            color = if (column.highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                        if (enabled) IconButton(onClick = { onNew(column.key) }) { Icon(Icons.Default.Add, contentDescription = stringResource(R.string.task_browser_new)) }
                    }
                    LazyColumn(Modifier.weight(1f).fillMaxWidth().onGloballyPositioned { controller.listBounds[column.key] = it.boundsInRoot() },
                        state = list, contentPadding = PaddingValues(bottom = contentBottom), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(column.tasks, key = { "${column.key}:${it.task.id}" }) { item ->
                            val key = TaskDragController.CardKey(column.key, item.task.id)
                            DisposableEffect(key) { onDispose { controller.cardBounds.remove(key) } }
                            Column {
                                if (targeted && controller.landing?.beforeTaskId == item.task.id) DropMarker()
                                card(column.key, item, Modifier.onGloballyPositioned { controller.cardBounds[key] = it.boundsInRoot() })
                            }
                        }
                        item(key = "drop-end:${column.key}") {
                            if (targeted && controller.landing?.beforeTaskId == null) DropMarker()
                            Spacer(Modifier.height(24.dp))
                        }
                    }
                }
            }
        }
        controller.active?.let { drag ->
            val point = drag.pointer - root.topLeft
            Surface(Modifier.offset { IntOffset(
                point.x.roundToInt().coerceIn(0, (root.width - previewSize.width).roundToInt().coerceAtLeast(0)),
                point.y.roundToInt().coerceIn(0, (root.height - previewSize.height).roundToInt().coerceAtLeast(0))) }
                .widthIn(max = 240.dp).onSizeChanged { previewSize = it }.testTag("task-drag-preview"), shadowElevation = 8.dp, shape = MaterialTheme.shapes.medium) {
                Column(Modifier.padding(8.dp)) {
                    Text(drag.baseline.snapshot?.tasks?.get(drag.taskId)?.title.orEmpty(), maxLines = 2)
                    Text(stringResource(if (controller.landing == null) R.string.task_drag_invalid else R.string.task_drag_ready), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun DropMarker() { HorizontalDivider(Modifier.padding(vertical = 4.dp), thickness = 3.dp, color = MaterialTheme.colorScheme.primary) }

@Composable
internal fun taskColumnTitle(column: ProjectedColumn): String = when (column.key) {
    TaskScopes.FALLBACK -> stringResource(R.string.task_management_fallback)
    TaskScopes.UNDATED -> stringResource(R.string.task_management_undated)
    else -> column.title
}
