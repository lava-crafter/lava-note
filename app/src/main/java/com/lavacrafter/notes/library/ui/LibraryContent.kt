package com.lavacrafter.notes.library.ui

import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.data.LibraryContentMode
import com.lavacrafter.notes.ui.design.component.LavaContextActions
import com.lavacrafter.notes.ui.design.component.LavaEmptyState
import com.lavacrafter.notes.ui.design.LocalLavaMotion
import java.text.DateFormat
import java.util.Date

@Composable
fun LibraryContent(
    mode: LibraryContentMode,
    entries: List<LibraryEntryUiModel>,
    modifier: Modifier = Modifier,
    emptyActionLabel: String? = null,
    onEmptyAction: (() -> Unit)? = null,
) {
    if (entries.isEmpty()) {
        LavaEmptyState(
            title = "No items here",
            description = "Create a note, import a PDF, or add a folder to get started.",
            actionLabel = emptyActionLabel,
            onAction = onEmptyAction,
            modifier = modifier,
        )
        return
    }
    val motion = LocalLavaMotion.current
    AnimatedContent(
        targetState = mode,
        modifier = modifier,
        transitionSpec = {
            fadeIn(tween(motion.standardMillis)) togetherWith fadeOut(tween(motion.microMillis))
        },
        label = "libraryContentMode",
    ) { currentMode ->
        when (currentMode) {
            LibraryContentMode.GRID -> LibraryGrid(entries, Modifier.fillMaxSize())
            LibraryContentMode.DETAILS -> LibraryDetails(entries, Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun LibraryGrid(entries: List<LibraryEntryUiModel>, modifier: Modifier) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(160.dp),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier,
    ) {
        items(entries, key = LibraryEntryUiModel::id) { entry -> LibraryGridCard(entry) }
    }
}

@Composable
private fun LibraryGridCard(entry: LibraryEntryUiModel) {
    LavaContextActions(
        actions = entry.contextActions,
        overflowContentDescription = "More actions for ${entry.title}",
        onClick = entry.onOpen,
        modifier = Modifier.fillMaxWidth().aspectRatio(0.86f).testTag("library-entry:${entry.id}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.medium),
        ) {
            EntryPreview(entry, Modifier.fillMaxWidth().weight(1f))
            Text(
                entry.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(12.dp, 10.dp, 52.dp, 2.dp),
            )
            entry.secondaryInfo?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.padding(12.dp, 0.dp, 12.dp, 10.dp),
                )
            }
        }
    }
}

@Composable
private fun EntryPreview(entry: LibraryEntryUiModel, modifier: Modifier) {
    val preview = remember(entry.note?.previewPath) { entry.note?.previewPath?.let(BitmapFactory::decodeFile) }
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.medium),
        contentAlignment = Alignment.Center,
    ) {
        if (preview != null) {
            androidx.compose.foundation.Image(
                bitmap = preview.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = if (entry.kind == LibraryEntryKind.FOLDER) Icons.Default.Folder else Icons.Default.Description,
                contentDescription = null,
                modifier = Modifier.size(42.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LibraryDetails(entries: List<LibraryEntryUiModel>, modifier: Modifier) {
    LazyColumn(modifier = modifier, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
        item { LibraryDetailsHeader() }
        items(entries, key = LibraryEntryUiModel::id) { entry ->
            LavaContextActions(
                actions = entry.contextActions,
                overflowContentDescription = "More actions for ${entry.title}",
                onClick = entry.onOpen,
                modifier = Modifier.fillMaxWidth().testTag("library-entry:${entry.id}"),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 52.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        if (entry.kind == LibraryEntryKind.FOLDER) Icons.Default.Folder else Icons.Default.Description,
                        contentDescription = null,
                        tint = if (entry.kind == LibraryEntryKind.FOLDER) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    Text(entry.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1.5f).padding(start = 12.dp))
                    Text(if (entry.kind == LibraryEntryKind.FOLDER) "Folder" else "Note", modifier = Modifier.weight(0.7f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        entry.createdAt?.let { DateFormat.getDateInstance().format(Date(it)) } ?: "—",
                        modifier = Modifier.weight(0.8f),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable
private fun LibraryDetailsHeader() {
    Row(modifier = Modifier.fillMaxWidth().padding(start = 52.dp, top = 8.dp, bottom = 8.dp, end = 52.dp)) {
        Text("Name", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1.5f))
        Text("Type", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(0.7f))
        Text("Created", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(0.8f))
        Text("Actions", style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(52.dp))
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outline)
}
