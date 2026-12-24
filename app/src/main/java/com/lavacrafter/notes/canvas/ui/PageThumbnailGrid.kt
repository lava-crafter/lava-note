// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.floor

@Composable
internal fun PageThumbnailColumn(
    pageIds: List<Long>,
    currentPageId: Long?,
    modifier: Modifier = Modifier,
    header: @Composable () -> Unit,
    pageContent: @Composable (Long) -> Unit,
) {
    val state = rememberLazyListState()
    val latestCurrent by rememberUpdatedState(currentPageId)
    val latestPageIds by rememberUpdatedState(pageIds)
    // Center once when pages first appear; reorders, inserts and deletes must not yank the list back.
    LaunchedEffect(pageIds.isNotEmpty()) {
        if (latestPageIds.isEmpty()) return@LaunchedEffect
        val id = snapshotFlow { latestCurrent }.first { it != null } ?: return@LaunchedEffect
        val index = latestPageIds.indexOf(id)
        if (index < 0) return@LaunchedEffect
        // The settings row occupies index zero. Measure the actual page row before centering it.
        state.scrollToItem(index + 1)
        val info = snapshotFlow { state.layoutInfo }.first { layout -> layout.visibleItemsInfo.any { it.key == id } }
        val item = info.visibleItemsInfo.first { it.key == id }
        state.scrollBy(item.offset + item.size / 2f - (info.viewportStartOffset + info.viewportEndOffset) / 2f)
    }
    Row(modifier.fillMaxSize()) {
        LazyColumn(state = state, modifier = Modifier.weight(1f).fillMaxHeight().testTag("pages-list"),
            verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
            item(key = "defaults") { header() }
            items(pageIds, key = { it }) { pageContent(it) }
        }
        PagesScrollbar(state)
    }
}

@Composable
private fun PagesScrollbar(state: LazyListState) {
    val scope = rememberCoroutineScope()
    var scrollJob by remember { mutableStateOf<Job?>(null) }
    val info = state.layoutInfo
    val count = info.totalItemsCount
    val scrollable = state.canScrollBackward || state.canScrollForward
    if (!scrollable || count == 0) return
    val visible = info.visibleItemsInfo
    val first = visible.firstOrNull() ?: return
    val last = visible.last()
    val start = (first.index + ((info.viewportStartOffset - first.offset).toFloat() / first.size.coerceAtLeast(1)).coerceIn(0f, 1f)) / count
    val end = (last.index + ((info.viewportEndOffset - last.offset).toFloat() / last.size.coerceAtLeast(1)).coerceIn(0f, 1f)) / count
    val fraction = (end - start).coerceIn(0f, 1f)
    val progress = if (!state.canScrollForward) 1f else (start / (1f - fraction).coerceAtLeast(0.001f)).coerceIn(0f, 1f)
    val latestProgress by rememberUpdatedState(progress)
    val latestFraction by rememberUpdatedState(fraction)
    val trackColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.15f)
    val thumbColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)
    val description = stringResource(R.string.pages_scrollbar)
    // Gesture handlers keep the first composition's closure, so read the item count when scrolling.
    fun scrollTo(value: Float) {
        scrollJob?.cancel()
        scrollJob = scope.launch {
            val count = state.layoutInfo.totalItemsCount
            if (count == 0) return@launch
            if (value >= 1f) {
                state.scrollToItem(count - 1)
                return@launch
            }
            val position = value.coerceIn(0f, 1f) * count * (1f - latestFraction)
            val index = floor(position).toInt().coerceIn(0, count - 1)
            state.scrollToItem(index)
            val measured = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
            if (measured != null) state.scrollBy(measured.offset + (position - index).coerceIn(0f, 1f) * measured.size - state.layoutInfo.viewportStartOffset)
        }
    }
    Canvas(Modifier.width(24.dp).fillMaxHeight().testTag("pages-scrollbar")
        .semantics {
            contentDescription = description
            progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f)
            setProgress { scrollTo(it); true }
        }
        .pointerInput(state) {
            detectTapGestures { point ->
                val thumb = (size.height * latestFraction).coerceAtLeast(24.dp.toPx()).coerceAtMost(size.height.toFloat())
                scrollTo((point.y - thumb / 2) / (size.height - thumb).coerceAtLeast(1f))
            }
        }
        .pointerInput(state) {
            var grab = 0f
            var position = 0f
            detectDragGestures(onDragStart = { point ->
                val thumb = (size.height * latestFraction).coerceAtLeast(24.dp.toPx()).coerceAtMost(size.height.toFloat())
                val top = latestProgress * (size.height - thumb)
                grab = if (point.y in top..(top + thumb)) point.y - top else thumb / 2
                position = point.y
                scrollTo((position - grab) / (size.height - thumb).coerceAtLeast(1f))
            }, onDrag = { change, amount ->
                change.consume()
                position += amount.y
                val thumb = (size.height * latestFraction).coerceAtLeast(24.dp.toPx()).coerceAtMost(size.height.toFloat())
                scrollTo((position - grab) / (size.height - thumb).coerceAtLeast(1f))
            })
        }) {
        val thumb = (size.height * fraction).coerceAtLeast(24.dp.toPx()).coerceAtMost(size.height)
        drawRoundRect(trackColor, Offset(size.width / 2 - 2.dp.toPx(), 0f), Size(4.dp.toPx(), size.height), androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
        drawRoundRect(thumbColor, Offset(size.width / 2 - 3.dp.toPx(), progress * (size.height - thumb)), Size(6.dp.toPx(), thumb), androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()))
    }
}
