// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.lavacrafter.notes.R
import com.lavacrafter.notes.ui.design.LocalLavaMotion
import com.lavacrafter.notes.ui.design.component.dragScrollSpeed
import com.lavacrafter.notes.ui.design.component.longPressMenuOrDrag
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.floor

/** At least two; more where each stays wide enough to recognize a page. */
internal fun pageGridColumns(width: Dp): Int =
    ((width + PageGridSpacing) / (MIN_PAGE_CELL_WIDTH + PageGridSpacing)).toInt().coerceAtLeast(2)

/** [pageIds] with [pageId] at [index] of the result, which is where a move puts it. */
internal fun pageOrderWith(pageIds: List<Long>, pageId: Long, index: Int): List<Long> =
    pageIds.filterTo(ArrayList(pageIds.size)) { it != pageId }.apply { add(index.coerceIn(0, size), pageId) }

/** A page that follows the finger. [order] is how the pages would be if it were dropped now. */
private class PageDrag(val pageId: Long, val grabbedAt: Offset, val size: IntSize, position: Offset, order: List<Long>) {
    var position by mutableStateOf(position)
    var order by mutableStateOf(order)
}

/** The cell at [index] of the pages, and the quarter of it that the finger is in. */
private data class DropPlace(val index: Int, val right: Boolean, val lower: Boolean)

private val AFTER_THE_LAST = DropPlace(Int.MAX_VALUE, right = false, lower = false)

/**
 * The pages of a note in a grid, with [header] above them and [footer] in the cell after the last.
 * A long press on a page opens its menu ([onPageMenu]), or drags it to another place: the others make
 * room, and dropping it calls [onMovePage] with its new index. That returns whether the move began;
 * until [moveInFlight] ends the pages stay as they were dropped.
 */
@Composable
internal fun PageThumbnailGrid(
    pageIds: List<Long>,
    currentPageId: Long?,
    modifier: Modifier = Modifier,
    actionsEnabled: Boolean = true,
    moveInFlight: Boolean = false,
    onPageMenu: (Long) -> Unit = {},
    onMovePage: (pageId: Long, index: Int) -> Boolean = { _, _ -> false },
    header: @Composable () -> Unit,
    footer: (@Composable (cellWidth: Dp) -> Unit)? = null,
    draggedPage: @Composable (pageId: Long, cellWidth: Dp) -> Unit = { _, _ -> },
    pageContent: @Composable (pageId: Long, index: Int, cellWidth: Dp) -> Unit,
) {
    val state = rememberLazyGridState()
    val latestCurrent by rememberUpdatedState(currentPageId)
    val latestPageIds by rememberUpdatedState(pageIds)
    val latestInFlight by rememberUpdatedState(moveInFlight)
    var pressedPageId by remember { mutableStateOf<Long?>(null) }
    var drag by remember { mutableStateOf<PageDrag?>(null) }
    var droppedOrder by remember { mutableStateOf<List<Long>?>(null) }
    val shownPageIds = drag?.order ?: droppedOrder ?: pageIds

    // Center once when pages first appear; reorders, inserts and deletes must not yank the grid back.
    LaunchedEffect(pageIds.isNotEmpty()) {
        if (latestPageIds.isEmpty()) return@LaunchedEffect
        val id = snapshotFlow { latestCurrent }.first { it != null } ?: return@LaunchedEffect
        val index = latestPageIds.indexOf(id)
        if (index < 0) return@LaunchedEffect
        // Measure the row before centering it.
        state.scrollToItem(index + FIRST_PAGE_ITEM)
        val info = snapshotFlow { state.layoutInfo }.first { layout -> layout.visibleItemsInfo.any { it.key == id } }
        val item = info.visibleItemsInfo.first { it.key == id }
        state.scrollBy(item.offset.y + item.size.height / 2f - (info.viewportStartOffset + info.viewportEndOffset) / 2f)
    }
    // Read before the new pages are laid out, as they can push the footer out of sight.
    val footerWasShown = remember(pageIds) {
        Snapshot.withoutReadObservation { state.layoutInfo.visibleItemsInfo.any { it.key == FOOTER_KEY } }
    }
    // Pages that came, went or moved meanwhile leave no place that the drag could mean.
    val previousPageIds = remember { arrayOf(pageIds) }
    LaunchedEffect(pageIds) {
        drag = null
        droppedOrder = null
        val previous = previousPageIds[0]
        previousPageIds[0] = pageIds
        // A page added with the footer took its cell; the footer went on, maybe out of sight.
        if (footerWasShown && previous.isNotEmpty() && pageIds.size == previous.size + 1 && pageIds.last() !in previous) {
            state.animateScrollToItem(FIRST_PAGE_ITEM + pageIds.size)
        }
    }
    LaunchedEffect(droppedOrder) {
        if (droppedOrder == null) return@LaunchedEffect
        // A move that ended at once may never be seen in flight.
        withTimeoutOrNull(500) { snapshotFlow { latestInFlight }.first { it } }
        snapshotFlow { latestInFlight }.first { !it }
        // It failed, or the pages above have changed already.
        droppedOrder = null
    }

    fun pageAt(position: Offset): LazyGridItemInfo? {
        val layout = state.layoutInfo
        val y = position.y + layout.viewportStartOffset
        return layout.visibleItemsInfo.firstOrNull { item ->
            item.key is Long && position.x >= item.offset.x && position.x < item.offset.x + item.size.width &&
                y >= item.offset.y && y < item.offset.y + item.size.height
        }
    }

    fun placeAt(position: Offset): DropPlace? {
        val layout = state.layoutInfo
        val y = position.y + layout.viewportStartOffset
        pageAt(position)?.let { item ->
            return DropPlace(
                index = item.index - FIRST_PAGE_ITEM,
                right = position.x >= item.offset.x + item.size.width / 2f,
                lower = y >= item.offset.y + item.size.height / 2f,
            )
        }
        // No page is there, so this cannot be the lower part of one beside a shorter footer.
        val last = layout.visibleItemsInfo.lastOrNull() ?: return null
        val belowAll = last.index == layout.totalItemsCount - 1 && y > last.offset.y + last.size.height
        val overFooter = last.key == FOOTER_KEY && position.x >= last.offset.x && position.x < last.offset.x + last.size.width && y >= last.offset.y
        return if (belowAll || overFooter) AFTER_THE_LAST else null
    }

    /** Beyond the upper or lower edge the outermost row counts, which is what scrolls past there. */
    fun inView(position: Offset) = position.copy(y = position.y.coerceIn(0f, (state.layoutInfo.viewportSize.height - 1f).coerceAtLeast(0f)))

    /**
     * The dragged page takes the place of the one under the finger. Between pages it keeps its place.
     * Another order can change the height of the rows, and so what is under the finger. That alone must not
     * move the page again, or it would jump to and fro: the finger has to get somewhere else [from] where it was.
     */
    fun updateTarget(dragged: PageDrag, from: Offset) {
        val place = placeAt(inView(dragged.position)) ?: return
        if (place == placeAt(from)) return
        // By cell, not by the page in it: that is from before a change of order that is not laid out yet.
        val target = place.index.coerceAtMost(dragged.order.lastIndex)
        if (target !in dragged.order.indices || dragged.order[target] == dragged.pageId) return
        dragged.order = pageOrderWith(dragged.order, dragged.pageId, target)
        // The grid would follow its first page to wherever that went.
        state.requestScrollToItem(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
    }

    val density = LocalDensity.current
    LaunchedEffect(drag) {
        val dragged = drag ?: return@LaunchedEffect
        val edge = with(density) { 56.dp.toPx() }
        val maxSpeed = with(density) { 900.dp.toPx() }
        fun speed() = dragScrollSpeed(dragged.position.y, state.layoutInfo.viewportSize.height.toFloat(), edge, maxSpeed)
        // Frames are only asked for while there is something to scroll.
        snapshotFlow { speed().let { it < 0f && state.canScrollBackward || it > 0f && state.canScrollForward } }.collectLatest { scrolls ->
            if (!scrolls) return@collectLatest
            var last = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val scrolled = state.scrollBy(speed() * (now - last) / 1_000_000_000f)
                if (scrolled != 0f) updateTarget(dragged, from = inView(dragged.position) - Offset(0f, scrolled))
                last = now
            }
        }
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val gridWidth = maxWidth - ScrollbarWidth
        val columns = pageGridColumns(gridWidth)
        val cellWidth = (gridWidth - PageGridSpacing * (columns - 1)) / columns
        val motion = LocalLavaMotion.current
        Row(Modifier.fillMaxSize()) {
            Box(
                Modifier.weight(1f).fillMaxHeight().longPressMenuOrDrag(
                    canPress = { !state.isScrollInProgress },
                    onLongPress = { position ->
                        pressedPageId = if (actionsEnabled && !moveInFlight && droppedOrder == null) pageAt(position)?.key as Long? else null
                        pressedPageId != null
                    },
                    onMenu = { pressedPageId?.let(onPageMenu) },
                    onDragStart = { start ->
                        val item = pageAt(start)?.takeIf { it.key == pressedPageId }
                        if (item != null) {
                            val corner = Offset(item.offset.x.toFloat(), (item.offset.y - state.layoutInfo.viewportStartOffset).toFloat())
                            drag = PageDrag(item.key as Long, start - corner, item.size, start, latestPageIds)
                        }
                    },
                    onDrag = { position ->
                        drag?.let {
                            val from = inView(it.position)
                            it.position = position
                            updateTarget(it, from)
                        }
                    },
                    onDragEnd = {
                        drag?.let { dragged ->
                            if (dragged.order != latestPageIds && onMovePage(dragged.pageId, dragged.order.indexOf(dragged.pageId))) {
                                droppedOrder = dragged.order
                            }
                        }
                        drag = null
                    },
                    onDragCancel = { drag = null },
                ),
            ) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    state = state,
                    modifier = Modifier.fillMaxSize().testTag("pages-list"),
                    horizontalArrangement = Arrangement.spacedBy(PageGridSpacing),
                    verticalArrangement = Arrangement.spacedBy(PageGridSpacing),
                    contentPadding = PaddingValues(vertical = 8.dp),
                ) {
                    item(key = "defaults", span = { GridItemSpan(maxLineSpan) }) { header() }
                    itemsIndexed(shownPageIds, key = { _, id -> id }) { index, id ->
                        Box(
                            Modifier
                                .animateItem(fadeInSpec = null, placementSpec = motion.fastCalmSpatial(), fadeOutSpec = null)
                                // Its place stays free; the page itself is under the finger.
                                .graphicsLayer { alpha = if (drag?.pageId == id) 0.25f else 1f },
                        ) { pageContent(id, index, cellWidth) }
                    }
                    if (footer != null) item(key = FOOTER_KEY) { footer(cellWidth) }
                }
                drag?.let { dragged ->
                    Box(
                        Modifier
                            .zIndex(1f)
                            .width(with(density) { dragged.size.width.toDp() })
                            .graphicsLayer {
                                translationX = dragged.position.x - dragged.grabbedAt.x
                                translationY = dragged.position.y - dragged.grabbedAt.y
                                scaleX = 1.05f
                                scaleY = 1.05f
                            }
                            .clearAndSetSemantics { testTag = "pages-dragged" },
                    ) { draggedPage(dragged.pageId, cellWidth) }
                }
            }
            Box(Modifier.width(ScrollbarWidth).fillMaxHeight()) { PagesScrollbar(state, columns) }
        }
    }
}

/** The row of the item at [index]: the header has the first one to itself. */
internal fun pageGridRow(index: Int, columns: Int): Int = if (index < FIRST_PAGE_ITEM) 0 else 1 + (index - FIRST_PAGE_ITEM) / columns

/** The first item of [row]. */
internal fun pageGridRowStart(row: Int, columns: Int): Int = if (row <= 0) 0 else FIRST_PAGE_ITEM + (row - 1) * columns

@Composable
private fun PagesScrollbar(state: LazyGridState, columns: Int) {
    val scope = rememberCoroutineScope()
    var scrollJob by remember { mutableStateOf<Job?>(null) }
    val info = state.layoutInfo
    val scrollable = state.canScrollBackward || state.canScrollForward
    if (!scrollable || info.totalItemsCount == 0) return
    val rows = pageGridRow(info.totalItemsCount - 1, columns) + 1
    val visible = info.visibleItemsInfo
    val firstRow = pageGridRow((visible.firstOrNull() ?: return).index, columns)
    val lastRow = pageGridRow(visible.last().index, columns)
    val first = visible.filter { pageGridRow(it.index, columns) == firstRow }.maxBy { it.size.height }
    val last = visible.filter { pageGridRow(it.index, columns) == lastRow }.maxBy { it.size.height }
    val start = (firstRow + ((info.viewportStartOffset - first.offset.y).toFloat() / first.size.height.coerceAtLeast(1)).coerceIn(0f, 1f)) / rows
    val end = (lastRow + ((info.viewportEndOffset - last.offset.y).toFloat() / last.size.height.coerceAtLeast(1)).coerceIn(0f, 1f)) / rows
    val fraction = (end - start).coerceIn(0f, 1f)
    val progress = if (!state.canScrollForward) 1f else (start / (1f - fraction).coerceAtLeast(0.001f)).coerceIn(0f, 1f)
    val latestProgress by rememberUpdatedState(progress)
    val latestFraction by rememberUpdatedState(fraction)
    val latestColumns by rememberUpdatedState(columns)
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
            val rowCount = pageGridRow(count - 1, latestColumns) + 1
            val position = value.coerceIn(0f, 1f) * rowCount * (1f - latestFraction)
            val row = floor(position).toInt().coerceIn(0, rowCount - 1)
            state.scrollToItem(pageGridRowStart(row, latestColumns))
            val measured = state.layoutInfo.visibleItemsInfo.filter { pageGridRow(it.index, latestColumns) == row }.maxByOrNull { it.size.height }
            if (measured != null) {
                state.scrollBy(measured.offset.y + (position - row).coerceIn(0f, 1f) * measured.size.height - state.layoutInfo.viewportStartOffset)
            }
        }
    }
    Canvas(Modifier.width(ScrollbarWidth).fillMaxHeight().testTag("pages-scrollbar")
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

/** The header is the first item of the grid. */
private const val FIRST_PAGE_ITEM = 1
private const val FOOTER_KEY = "add-page"
private val MIN_PAGE_CELL_WIDTH = 104.dp
private val PageGridSpacing = 12.dp
private val ScrollbarWidth = 24.dp
