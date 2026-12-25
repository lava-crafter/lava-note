// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.folderIconColor
import com.lavacrafter.notes.folderIconOption
import com.lavacrafter.notes.library.FolderHierarchy
import com.lavacrafter.notes.library.MAX_FOLDER_DEPTH
import com.lavacrafter.notes.ui.design.component.dragScrollSpeed
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.collectLatest

internal sealed interface LibraryDragItem {
    /** [from]: the folders the notes are in now, null for the top level. [title] names the one under the finger. */
    data class Notes(val ids: Set<Long>, val from: Set<Long?>, val title: String) : LibraryDragItem
    data class Folder(val folder: FolderEntity) : LibraryDragItem
}

internal sealed interface LibraryDropTarget {
    /** Null is the top level. */
    data class Folder(val id: Long?) : LibraryDropTarget
    data object Trash : LibraryDropTarget
}

internal enum class LibraryDropEffect {
    MOVES,

    /** What is dragged is there already. */
    STAYS,

    /** A folder cannot go into itself, nor where the tree would get too deep. */
    REFUSED,
}

internal fun libraryDropEffect(item: LibraryDragItem, target: LibraryDropTarget, hierarchy: FolderHierarchy): LibraryDropEffect = when (target) {
    LibraryDropTarget.Trash -> LibraryDropEffect.MOVES
    is LibraryDropTarget.Folder -> when (item) {
        is LibraryDragItem.Notes -> if (item.from == setOf(target.id)) LibraryDropEffect.STAYS else LibraryDropEffect.MOVES
        is LibraryDragItem.Folder -> when {
            hierarchy.wouldExceedDepthLimit(item.folder.id, target.id, MAX_FOLDER_DEPTH) -> LibraryDropEffect.REFUSED
            item.folder.parentId == target.id -> LibraryDropEffect.STAYS
            else -> LibraryDropEffect.MOVES
        }
    }
}

/** Notes or a folder dragged over the library. All positions are in the root's coordinates. */
@Stable
internal class LibraryDragState {
    var item by mutableStateOf<LibraryDragItem?>(null)
        private set
    var position by mutableStateOf(Offset.Zero)
        private set

    /** What the finger is over, if dropping there moves something. */
    var target by mutableStateOf<LibraryDropTarget?>(null)
        private set

    /** The folder of a pane under the finger, also one that what is dragged is in already. */
    var heldPaneFolder by mutableStateOf<Long?>(null)
        private set

    /** The hierarchy that decides what is allowed. */
    var hierarchy = FolderHierarchy(emptyList())
    var onDrop: (LibraryDragItem, LibraryDropTarget) -> Unit = { _, _ -> }

    private data class AreaKey(val target: LibraryDropTarget, val inPane: Boolean)

    /** Only of what is on the screen: an area leaves with its row. */
    private val areas = HashMap<AreaKey, Rect>()

    /** The drag began in a folder pane that covers the content, which is then out of reach. */
    var paneOnly = false
        private set

    /** What floats over the content: a folder behind it takes no drop. */
    private val covers = HashMap<Any, Rect>()

    fun effect(target: LibraryDropTarget): LibraryDropEffect? = item?.let { libraryDropEffect(it, target, hierarchy) }

    fun start(item: LibraryDragItem, position: Offset, paneOnly: Boolean) {
        this.paneOnly = paneOnly
        this.item = item
        move(position)
    }

    fun move(position: Offset) {
        if (item == null) return
        this.position = position
        findTarget()
    }

    /** Whether it was dropped on something that takes it. */
    fun end(): Boolean {
        val dropped = item
        val onto = target
        cancel()
        if (dropped == null || onto == null) return false
        onDrop(dropped, onto)
        return true
    }

    fun cancel() {
        item = null
        target = null
        heldPaneFolder = null
    }

    fun place(target: LibraryDropTarget, inPane: Boolean, bounds: Rect) {
        areas[AreaKey(target, inPane)] = bounds
        // What is under a finger that holds still changes when the list scrolls.
        if (item != null) findTarget()
    }

    fun remove(target: LibraryDropTarget, inPane: Boolean) {
        areas.remove(AreaKey(target, inPane))
        if (item != null) findTarget()
    }

    fun cover(key: Any, bounds: Rect) {
        covers[key] = bounds
        if (item != null) findTarget()
    }

    fun uncover(key: Any) {
        covers.remove(key)
        if (item != null) findTarget()
    }

    private fun findTarget() {
        val contentInReach = !paneOnly && covers.values.none { it.contains(position) }
        val under = areas.entries.firstOrNull { (key, bounds) -> (key.inPane || contentInReach) && bounds.contains(position) }?.key
        val effect = under?.let { effect(it.target) }
        target = under?.target?.takeIf { effect == LibraryDropEffect.MOVES }
        heldPaneFolder = (under?.target as? LibraryDropTarget.Folder)?.id.takeIf { under?.inPane == true && effect != LibraryDropEffect.REFUSED }
    }
}

/** A place to drop on. It is outlined under the finger, and dimmed while it cannot take what is dragged. */
@Composable
internal fun Modifier.libraryDropTarget(drag: LibraryDragState?, target: LibraryDropTarget, inPane: Boolean): Modifier {
    if (drag == null) return this
    DisposableEffect(drag, target, inPane) { onDispose { drag.remove(target, inPane) } }
    val positioned = onGloballyPositioned { drag.place(target, inPane, it.boundsInRoot()) }
    return when {
        drag.target == target -> positioned.border(2.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.medium)
        drag.effect(target) == LibraryDropEffect.REFUSED -> positioned.alpha(0.38f)
        else -> positioned
    }
}

/** For what floats over the content: letting go over it drops nothing into the folder behind it. */
@Composable
internal fun Modifier.coversLibraryDropTargets(drag: LibraryDragState): Modifier {
    val key = remember { Any() }
    DisposableEffect(drag, key) { onDispose { drag.uncover(key) } }
    return onGloballyPositioned { drag.cover(key, it.boundsInRoot()) }
}

/**
 * Scrolls [state] while something is held near the upper or lower edge of [bounds], in the root's coordinates.
 * The content, which is not [inPane], stays where it is during a drag in a pane over it.
 */
@Composable
internal fun ScrollAtEdgesWhileDragging(drag: LibraryDragState?, state: ScrollableState, inPane: Boolean, bounds: () -> Rect) {
    val density = LocalDensity.current
    val dragging = drag?.item != null
    LaunchedEffect(dragging, state) {
        if (drag == null || !dragging || (drag.paneOnly && !inPane)) return@LaunchedEffect
        val edge = with(density) { 56.dp.toPx() }
        val maxSpeed = with(density) { 700.dp.toPx() }
        fun speed(): Float {
            val area = bounds()
            if (drag.position.x < area.left || drag.position.x >= area.right) return 0f
            return dragScrollSpeed(drag.position.y - area.top, area.height, edge, maxSpeed)
        }
        // Frames are only asked for while there is something to scroll.
        snapshotFlow { speed().let { it < 0f && state.canScrollBackward || it > 0f && state.canScrollForward } }.collectLatest { scrolls ->
            if (!scrolls) return@collectLatest
            var last = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                state.scrollBy(speed() * (now - last) / 1_000_000_000f)
                last = now
            }
        }
    }
}

/** What is dragged, above and beside the finger so that the target stays visible. [origin] is where the parent is in the root. */
@Composable
internal fun BoxScope.LibraryDragOverlay(drag: LibraryDragState, origin: () -> Offset) {
    val item = drag.item ?: return
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shadowElevation = 8.dp,
        modifier = Modifier
            // From the left in every language, as the finger's position is.
            .align(AbsoluteAlignment.TopLeft)
            .absoluteOffset {
                val at = drag.position - origin()
                IntOffset((at.x + 12.dp.toPx()).roundToInt(), (at.y - 60.dp.toPx()).roundToInt())
            }
            .widthIn(max = 220.dp)
            .testTag("library-drag"),
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (item) {
                is LibraryDragItem.Folder -> {
                    Icon(folderIconOption(item.folder.iconName).icon, contentDescription = null, tint = folderIconColor(item.folder.iconColor))
                    Text(item.folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                is LibraryDragItem.Notes -> {
                    Icon(Icons.Default.Description, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    val count = item.ids.size
                    Text(
                        if (count == 1) item.title else pluralStringResource(R.plurals.home_notes_dragged, count, count),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
