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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.LibraryContentMode
import com.lavacrafter.notes.folderIconColor
import com.lavacrafter.notes.folderIconOption
import com.lavacrafter.notes.ui.design.component.LavaContextActions
import com.lavacrafter.notes.ui.design.component.LavaEmptyState
import com.lavacrafter.notes.ui.design.LocalLavaMotion
import java.text.DateFormat
import java.util.Date

internal enum class LibraryDetailsPresentation {
    COMPACT_LIST,
    TABLE,
}

internal fun resolveLibraryDetailsPresentation(maxWidth: Dp): LibraryDetailsPresentation =
    if (maxWidth < 720.dp) {
        LibraryDetailsPresentation.COMPACT_LIST
    } else {
        LibraryDetailsPresentation.TABLE
    }

internal fun resolveLibraryGridMinCellWidth(maxWidth: Dp): Dp = when {
    maxWidth < 600.dp -> 160.dp
    maxWidth < 840.dp -> 180.dp
    else -> 220.dp
}

internal data class LibraryFolderCellSize(
    val width: Dp,
    val height: Dp,
)

internal fun resolveLibraryFolderCellSize(maxWidth: Dp): LibraryFolderCellSize = when {
    maxWidth < 600.dp -> LibraryFolderCellSize(width = 108.dp, height = 112.dp)
    maxWidth < 840.dp -> LibraryFolderCellSize(width = 132.dp, height = 120.dp)
    else -> LibraryFolderCellSize(width = 160.dp, height = 128.dp)
}

@Composable
fun LibraryContent(
    mode: LibraryContentMode,
    entries: List<LibraryEntryUiModel>,
    modifier: Modifier = Modifier,
    isSearchResult: Boolean = false,
    emptyActionLabel: String? = null,
    onEmptyAction: (() -> Unit)? = null,
) {
    if (entries.isEmpty()) {
        LavaEmptyState(
            title = stringResource(
                if (isSearchResult) R.string.home_library_search_empty_title else R.string.home_library_empty_title,
            ),
            description = stringResource(
                if (isSearchResult) R.string.home_library_search_empty_description else R.string.home_library_empty_description,
            ),
            actionLabel = emptyActionLabel,
            onAction = onEmptyAction,
            modifier = modifier,
        )
        return
    }
    val folders = entries.filter { it.kind == LibraryEntryKind.FOLDER }
    val notes = entries.filter { it.kind == LibraryEntryKind.NOTE }
    val motion = LocalLavaMotion.current
    BoxWithConstraints(modifier = modifier) {
        val detailsPresentation = resolveLibraryDetailsPresentation(maxWidth)
        val gridMinCellWidth = resolveLibraryGridMinCellWidth(maxWidth)
        val folderCellSize = resolveLibraryFolderCellSize(maxWidth)
        AnimatedContent(
            targetState = mode,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                fadeIn(tween(motion.standardMillis)) togetherWith fadeOut(tween(motion.microMillis))
            },
            label = "libraryContentMode",
        ) { currentMode ->
            when (currentMode) {
                LibraryContentMode.GRID -> LibraryGrid(folders, notes, gridMinCellWidth, folderCellSize, Modifier.fillMaxSize())
                LibraryContentMode.DETAILS -> LibraryDetails(folders, notes, detailsPresentation, folderCellSize, Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
private fun LibraryGrid(
    folders: List<LibraryEntryUiModel>,
    notes: List<LibraryEntryUiModel>,
    minCellWidth: Dp,
    folderCellSize: LibraryFolderCellSize,
    modifier: Modifier,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minCellWidth),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier,
    ) {
        if (folders.isNotEmpty()) {
            item(key = "folders-section", span = { GridItemSpan(maxLineSpan) }) {
                LibraryFolderSection(folders, folderCellSize)
            }
        }
        if (notes.isNotEmpty()) {
            item(key = "notes-heading", span = { GridItemSpan(maxLineSpan) }) {
                LibrarySectionTitle(R.string.home_notes, Modifier.testTag("library-notes-section"))
            }
            items(notes, key = LibraryEntryUiModel::id) { entry -> LibraryGridCard(entry) }
        }
    }
}

@Composable
private fun LibraryFolderSection(
    folders: List<LibraryEntryUiModel>,
    folderCellSize: LibraryFolderCellSize,
) {
    Column(modifier = Modifier.testTag("library-folders-section")) {
        LibrarySectionTitle(R.string.home_folders)
        LazyRow(
            contentPadding = PaddingValues(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(folders, key = LibraryEntryUiModel::id) { entry -> LibraryFolderItem(entry, folderCellSize) }
        }
    }
}

@Composable
private fun LibrarySectionTitle(titleRes: Int, modifier: Modifier = Modifier) {
    Text(
        text = stringResource(titleRes),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier,
    )
}

@Composable
private fun LibraryFolderItem(
    entry: LibraryEntryUiModel,
    cellSize: LibraryFolderCellSize,
) {
    val folder = requireNotNull(entry.folder) { "Folder entries must include their folder data." }
    Box(modifier = Modifier.testTag("library-folder:${folder.id}")) {
        LavaContextActions(
            actions = entry.contextActions,
            overflowContentDescription = stringResource(R.string.home_entry_actions_for, entry.title),
            onClick = entry.onOpen,
            modifier = Modifier
                .width(cellSize.width)
                .height(cellSize.height)
                .testTag("library-entry:${entry.id}"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.medium)
                    .padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = folderIconOption(folder.iconName).icon,
                    contentDescription = null,
                    tint = folderIconColor(folder.iconColor),
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("library-folder-icon:${folder.id}:${folderIconOption(folder.iconName).name}"),
                )
                Text(
                    entry.title,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun LibraryGridCard(entry: LibraryEntryUiModel) {
    LavaContextActions(
        actions = entry.contextActions,
        overflowContentDescription = stringResource(R.string.home_entry_actions_for, entry.title),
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
                modifier = Modifier.padding(12.dp, 10.dp, 12.dp, 2.dp),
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
    val preview = remember(entry.note?.previewPath, entry.note?.previewRevision) {
        entry.note?.previewPath?.let(BitmapFactory::decodeFile)
    }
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
                imageVector = Icons.Default.Description,
                contentDescription = null,
                modifier = Modifier.size(42.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LibraryDetails(
    folders: List<LibraryEntryUiModel>,
    notes: List<LibraryEntryUiModel>,
    presentation: LibraryDetailsPresentation,
    folderCellSize: LibraryFolderCellSize,
    modifier: Modifier,
) {
    LazyColumn(modifier = modifier, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
        if (folders.isNotEmpty()) {
            item(key = "folders-section") { LibraryFolderSection(folders, folderCellSize) }
        }
        if (notes.isNotEmpty()) {
            item(key = "notes-heading") {
                LibrarySectionTitle(
                    R.string.home_notes,
                    Modifier.padding(top = if (folders.isNotEmpty()) 20.dp else 0.dp).testTag("library-notes-section"),
                )
            }
            if (presentation == LibraryDetailsPresentation.TABLE) {
                item(key = "details-header") { LibraryDetailsHeader() }
            }
        }
        items(notes, key = LibraryEntryUiModel::id) { entry ->
            if (presentation == LibraryDetailsPresentation.COMPACT_LIST) {
                LibraryDetailsCompactRow(entry)
            } else {
                LibraryDetailsTableRow(entry)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable
private fun LibraryDetailsCompactRow(entry: LibraryEntryUiModel) {
    LavaContextActions(
        actions = entry.contextActions,
        overflowContentDescription = stringResource(R.string.home_entry_actions_for, entry.title),
        onClick = entry.onOpen,
        overflowModifier = Modifier.testTag("library-details-actions:${entry.id}"),
        modifier = Modifier.fillMaxWidth().testTag("library-entry:${entry.id}"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Default.Description,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp).testTag("library-details-icon:${entry.id}"),
            )
            Column(
                modifier = Modifier.weight(1f).padding(start = 12.dp),
            ) {
                Text(
                    entry.title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("library-details-title:${entry.id}"),
                )
                entry.detailsSecondaryText(stringResource(R.string.home_details_separator))?.let { secondaryText ->
                    Text(
                        secondaryText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("library-details-date:${entry.id}"),
                    )
                }
            }
        }
    }
}

@Composable
private fun LibraryDetailsTableRow(entry: LibraryEntryUiModel) {
    LavaContextActions(
        actions = entry.contextActions,
        overflowContentDescription = stringResource(R.string.home_entry_actions_for, entry.title),
        onClick = entry.onOpen,
        overflowModifier = Modifier.testTag("library-details-actions:${entry.id}"),
        modifier = Modifier.fillMaxWidth().testTag("library-entry:${entry.id}"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Default.Description,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp).testTag("library-details-icon:${entry.id}"),
            )
            Text(
                entry.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1.5f)
                    .padding(start = 12.dp)
                    .testTag("library-details-title:${entry.id}"),
            )
            Text(
                stringResource(R.string.home_entry_type_note),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(0.7f),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                entry.createdAt?.let { DateFormat.getDateInstance().format(Date(it)) }
                    ?: stringResource(R.string.home_details_unknown),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(0.8f).testTag("library-details-date:${entry.id}"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun LibraryEntryUiModel.detailsSecondaryText(separator: String): String? = buildList {
    createdAt?.let { add(DateFormat.getDateInstance().format(Date(it))) }
    secondaryInfo?.takeIf(String::isNotBlank)?.let(::add)
}.joinToString(separator).takeIf(String::isNotBlank)

@Composable
private fun LibraryDetailsHeader() {
    Row(modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
        Spacer(modifier = Modifier.width(36.dp))
        Text(stringResource(R.string.home_details_name), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1.5f))
        Text(stringResource(R.string.home_details_type), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(0.7f))
        Text(stringResource(R.string.home_details_created), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(0.8f))
        Text(stringResource(R.string.home_details_actions), style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(48.dp))
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outline)
}
