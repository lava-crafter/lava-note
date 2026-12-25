// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.library.BrowserNote
import com.lavacrafter.notes.ui.design.component.lavaFocusIndicator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A note or folder at the top of a note browser, with the reason why it is there under its name. */
data class NoteBrowserRelated(val noteId: String? = null, val folderId: Long? = null, val caption: String) {
    internal val key: String get() = if (noteId != null) "related:$noteId" else "related-folder:$folderId"
}

/** Drags a note out of the browser. Positions are in the root's coordinates. */
internal class NoteBrowserDrag(
    val onStart: ((String, String, Offset) -> Unit)?,
    val onMove: (Offset) -> Unit,
    val onEnd: () -> Unit,
    val onCancel: () -> Unit,
)

@Composable
internal fun Modifier.noteBrowserDrag(note: BrowserNote, drag: NoteBrowserDrag): Modifier {
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val current by rememberUpdatedState(drag)
    if (drag.onStart == null) return this
    return onGloballyPositioned { coordinates = it }.pointerInput(note.id, note.title) {
        var position = Offset.Zero
        detectDragGesturesAfterLongPress(
            onDragStart = { position = it; coordinates?.localToRoot(it)?.let { point -> current.onStart?.invoke(note.id, note.title, point) } },
            onDrag = { change, amount -> change.consume(); position += amount; coordinates?.localToRoot(position)?.let { current.onMove(it) } },
            onDragEnd = { current.onEnd() },
            onDragCancel = { current.onCancel() },
        )
    }
}

/** Recent notes by their first pages, in one row. */
@Composable
internal fun RecentNoteCovers(notes: List<BrowserNote>, currentNoteId: String?, onSelect: (String) -> Unit, drag: NoteBrowserDrag) {
    val listState = rememberLazyListState()
    // The note opened last comes to the front. The row would keep the cover in place that was there before.
    val order = "${notes.firstOrNull()?.id} $currentNoteId"
    // Saved, or the row would also go back to its start each time the list above and below it is scrolled.
    var shownOrder by rememberSaveable { mutableStateOf(order) }
    LaunchedEffect(order) {
        if (shownOrder != order) listState.scrollToItem(0)
        shownOrder = order
    }
    LazyRow(
        Modifier.testTag("note-browser-recent-covers"),
        state = listState,
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(notes, key = { it.id }) { note ->
            val isCurrent = note.id == currentNoteId
            Column(
                Modifier
                    .width(76.dp)
                    .testTag("note-browser-recent:${note.id}")
                    .semantics { selected = isCurrent }
                    .noteBrowserDrag(note, drag)
                    .lavaFocusIndicator()
                    .clip(MaterialTheme.shapes.small)
                    .clickable { onSelect(note.id) }
                    .padding(bottom = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                NoteCover(note, isCurrent)
                Text(note.title, style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun NoteCover(note: BrowserNote, isCurrent: Boolean) {
    val path = note.previewPath
    val picture by produceState(path?.let { NotePreviewCache.get(it, note.previewRevision) }, path, note.previewRevision) {
        value = path?.let { withContext(Dispatchers.IO) { NotePreviewCache.load(it, note.previewRevision) } }
    }
    val shape = MaterialTheme.shapes.extraSmall
    Box(Modifier.size(width = 76.dp, height = 100.dp), contentAlignment = Alignment.BottomCenter) {
        val shown = picture
        val ratio = if (shown != null) shown.width.toFloat() / shown.height else note.pageRatio
        Box(
            Modifier
                .aspectRatio(ratio.coerceIn(0.3f, 3f), matchHeightConstraintsFirst = ratio < 0.76f)
                .clip(shape)
                // Paper is white in the dark theme too.
                .background(Color.White)
                .border(if (isCurrent) 2.dp else 1.dp, if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, shape),
            contentAlignment = Alignment.Center,
        ) {
            if (shown != null) {
                Image(shown.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            } else {
                Icon(Icons.Default.Description, contentDescription = null, tint = Color.Black.copy(alpha = 0.38f), modifier = Modifier.size(24.dp))
            }
        }
    }
}
