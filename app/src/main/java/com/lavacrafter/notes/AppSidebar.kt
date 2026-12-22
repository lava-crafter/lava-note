// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Note
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.library.DEFAULT_FOLDER_ICON_COLOR
import com.lavacrafter.notes.library.DEFAULT_FOLDER_ICON_NAME
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.library.TRASH_FOLDER_ID
import com.lavacrafter.notes.ui.design.component.LavaButton
import com.lavacrafter.notes.ui.design.component.LavaButtonStyle
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaTooltip
import com.lavacrafter.notes.ui.design.component.lavaFocusIndicator

/** The places of the home library above the folder tree: Home Folder and All Notes. */
@Composable
private fun LibraryPlacesTop(selectedFolderId: Long?, onFolderSelected: (Long?) -> Unit) {
    LibraryPlaceItem(
        label = stringResource(R.string.home_folder),
        icon = Icons.Default.Home,
        selected = selectedFolderId == HOME_FOLDER_ID,
        onClick = { onFolderSelected(HOME_FOLDER_ID) },
        modifier = Modifier.automationTag(AutomationTags.homeFolder),
    )
    LibraryPlaceItem(
        label = stringResource(R.string.home_all_notes),
        icon = Icons.AutoMirrored.Filled.Note,
        selected = selectedFolderId == null,
        onClick = { onFolderSelected(null) },
        modifier = Modifier.automationTag(AutomationTags.homeAllNotes),
    )
}

@Composable
private fun LibraryTrashItem(selectedFolderId: Long?, onFolderSelected: (Long?) -> Unit) {
    LibraryPlaceItem(
        label = stringResource(R.string.home_trash),
        icon = Icons.Default.Delete,
        selected = selectedFolderId == TRASH_FOLDER_ID,
        onClick = { onFolderSelected(TRASH_FOLDER_ID) },
        modifier = Modifier.testTag("home-scope-trash"),
    )
}

@Composable
private fun LibraryPlaceItem(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    NavigationDrawerItem(
        label = { Text(label) },
        selected = selected,
        onClick = onClick,
        icon = { Icon(icon, contentDescription = null) },
        shape = MaterialTheme.shapes.extraLarge,
        modifier = modifier
            .padding(horizontal = 8.dp)
            .heightIn(min = 48.dp),
    )
}

@Composable
private fun FolderSectionHeader(onAddFolder: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
    ) {
        Text(
            text = stringResource(R.string.home_folders),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        LavaTooltip(text = stringResource(R.string.home_add_folder)) {
            LavaIconButton(
                onClick = onAddFolder,
                contentDescription = stringResource(R.string.home_add_folder),
                modifier = Modifier.automationTag(AutomationTags.homeNewFolder),
            ) {
                Icon(
                    Icons.Default.Add,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

private val CompactSidebarHeight = 480.dp

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FolderTreeRow(
    node: SidebarFolderTreeNode,
    isCollapsed: Boolean,
    selected: Boolean,
    onToggleExpanded: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onAddSubfolder: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val rowBackground = if (selected) colors.secondaryContainer else Color.Transparent
    val contentColor = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(MaterialTheme.shapes.large)
            .background(rowBackground)
            .automationTag(AutomationTags.folderItem(node.folder.id))
            .lavaFocusIndicator()
            .semantics {
                role = Role.Button
                this.selected = selected
            }
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .heightIn(min = 48.dp)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FolderTreeGuide(
            node = node,
            isCollapsed = isCollapsed,
            lineColor = colors.outlineVariant,
            iconColor = contentColor,
            onToggleExpanded = onToggleExpanded,
        )
        Icon(
            folderIconOption(node.folder.iconName).icon,
            contentDescription = null,
            modifier = Modifier.size(22.dp),
            tint = folderIconColor(node.folder.iconColor),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = node.folder.name,
            modifier = Modifier.weight(1f),
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (onAddSubfolder != null) {
            val addSubfolderDescription = stringResource(
                R.string.home_add_subfolder,
                node.folder.name,
            )
            LavaTooltip(text = addSubfolderDescription) {
                LavaIconButton(
                    onClick = onAddSubfolder,
                    contentDescription = addSubfolderDescription,
                    contentColor = contentColor,
                ) {
                    Icon(
                        Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        val folderOptionsDescription = stringResource(
            R.string.home_folder_options_for,
            node.folder.name,
        )
        LavaTooltip(text = folderOptionsDescription) {
            LavaIconButton(
                onClick = onLongClick,
                contentDescription = folderOptionsDescription,
                contentColor = contentColor,
            ) {
                Icon(
                    Icons.Default.MoreVert,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun FolderTreeGuide(
    node: SidebarFolderTreeNode,
    isCollapsed: Boolean,
    lineColor: Color,
    iconColor: Color,
    onToggleExpanded: () -> Unit,
) {
    val layout = folderTreeGuideLayout(node.depth)

    Box(
        modifier = Modifier
            .width(layout.width)
            .height(48.dp)
            .drawBehind {
                layout.verticalLineX?.let { lineX ->
                    drawLine(
                        color = lineColor,
                        start = androidx.compose.ui.geometry.Offset(
                            lineX.toPx(),
                            FolderTreeGuideVerticalInset.toPx(),
                        ),
                        end = androidx.compose.ui.geometry.Offset(
                            lineX.toPx(),
                            size.height - FolderTreeGuideVerticalInset.toPx(),
                        ),
                        strokeWidth = FolderTreeGuideStrokeWidth.toPx(),
                    )
                }
            },
        contentAlignment = Alignment.CenterEnd,
    ) {
        if (node.hasChildren) {
            val toggleDescription = stringResource(
                if (isCollapsed) R.string.home_expand_folder else R.string.home_collapse_folder,
                node.folder.name,
            )
            LavaIconButton(
                onClick = onToggleExpanded,
                contentDescription = toggleDescription,
                contentColor = iconColor,
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .lavaFocusIndicator(),
            ) {
                Icon(
                    imageVector = if (isCollapsed) {
                        Icons.Default.KeyboardArrowRight
                    } else {
                        Icons.Default.KeyboardArrowDown
                    },
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = iconColor,
                )
            }
        }
    }
}

internal data class FolderTreeGuideLayout(
    val width: androidx.compose.ui.unit.Dp,
    val verticalLineX: androidx.compose.ui.unit.Dp?,
)

internal fun folderTreeGuideLayout(depth: Int): FolderTreeGuideLayout {
    require(depth >= 0)
    return FolderTreeGuideLayout(
        width = FolderTreeToggleSlot + FolderTreeIndent * depth,
        verticalLineX = if (depth == 0) null else FolderTreeIndent * (depth - 0.5f),
    )
}

private val FolderTreeIndent = 16.dp
private val FolderTreeToggleSlot = 28.dp
private val FolderTreeGuideVerticalInset = 8.dp
private val FolderTreeGuideStrokeWidth = 1.dp

/**
 * The home library's second level: Home Folder and All Notes, the folder tree, and Trash. The
 * same pane goes in the drawer, the floating pane and the permanent pane. In a short window
 * everything scrolls together, so the tree keeps some room.
 */
@Composable
internal fun FolderPane(
    folders: List<FolderEntity>,
    selectedFolderId: Long?,
    collapsedFolderIds: Set<Long>,
    onCollapsedFolderIdsChange: (Set<Long>) -> Unit,
    onFolderSelected: (Long?) -> Unit,
    onAddFolder: (String, Long?, String, String) -> Unit,
    onFolderLongClick: (FolderEntity) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showAddFolderDialog by remember { mutableStateOf(false) }
    var addFolderParentId by remember { mutableStateOf<Long?>(null) }
    val openRootAddFolderDialog = {
        addFolderParentId = null
        showAddFolderDialog = true
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxHeight()
            .fillMaxWidth()
            // The pane's background goes behind the system bars, its items stay clear of them. The
            // drawer and the bottom bar consume what they already keep clear.
            .windowInsetsPadding(
                WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Vertical),
            )
            .padding(vertical = 16.dp),
    ) {
        val isCompactHeight = maxHeight < CompactSidebarHeight
        Column(modifier = Modifier.fillMaxSize()) {
            if (!isCompactHeight) {
                LibraryPlacesTop(selectedFolderId, onFolderSelected)
                Spacer(modifier = Modifier.height(16.dp))
                FolderSectionHeader(onAddFolder = openRootAddFolderDialog)
            }
            val folderTree = remember(folders, collapsedFolderIds) {
                buildSidebarFolderTree(folders, collapsedFolderIds)
            }
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .automationTag(AutomationTags.homeFolderList),
            ) {
                if (isCompactHeight) {
                    item(key = "places") { Column { LibraryPlacesTop(selectedFolderId, onFolderSelected) } }
                    item(key = "folder-header") { FolderSectionHeader(onAddFolder = openRootAddFolderDialog) }
                }
                items(folderTree, key = { it.folder.id }) { node ->
                    FolderTreeRow(
                        node = node,
                        isCollapsed = node.folder.id in collapsedFolderIds,
                        selected = selectedFolderId == node.folder.id,
                        onToggleExpanded = {
                            onCollapsedFolderIdsChange(
                                if (node.folder.id in collapsedFolderIds) {
                                    collapsedFolderIds - node.folder.id
                                } else {
                                    collapsedFolderIds + node.folder.id
                                },
                            )
                        },
                        onClick = { onFolderSelected(node.folder.id) },
                        onLongClick = { onFolderLongClick(node.folder) },
                        onAddSubfolder = if (node.depth < 9) {
                            {
                                addFolderParentId = node.folder.id
                                showAddFolderDialog = true
                            }
                        } else {
                            null
                        },
                    )
                }
                if (isCompactHeight) {
                    item(key = "trash") { LibraryTrashItem(selectedFolderId, onFolderSelected) }
                }
            }
            if (!isCompactHeight) {
                Spacer(modifier = Modifier.height(8.dp))
                LibraryTrashItem(selectedFolderId, onFolderSelected)
            }
        }
    }

    if (showAddFolderDialog) {
        AddFolderDialog(
            folders = folders,
            initialParentId = addFolderParentId,
            onDismiss = { showAddFolderDialog = false },
            onAddFolder = { name, parentId, iconName, iconColor ->
                onAddFolder(name, parentId, iconName, iconColor)
                showAddFolderDialog = false
            },
        )
    }
}

@Composable
private fun AddFolderDialog(
    folders: List<FolderEntity>,
    initialParentId: Long?,
    onDismiss: () -> Unit,
    onAddFolder: (String, Long?, String, String) -> Unit,
) {
    var newFolderName by remember { mutableStateOf("") }
    var selectedParentId by remember(initialParentId) { mutableStateOf(initialParentId) }
    var selectedIconName by remember { mutableStateOf(DEFAULT_FOLDER_ICON_NAME) }
    var selectedIconColor by remember { mutableStateOf(DEFAULT_FOLDER_ICON_COLOR) }
    val folderTree = remember(folders) { buildFolderTree(folders) }
    val trimmedName = newFolderName.trim()
    val nameCodePoints = trimmedName.codePointCount(0, trimmedName.length)
    val selectedParentDepth = folderTree.firstOrNull { it.folder.id == selectedParentId }?.depth ?: -1

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.home_new_folder)) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = folderDialogContentMaxHeight())
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    placeholder = { Text(stringResource(R.string.home_folder_name)) },
                    singleLine = true,
                    supportingText = {
                        Text(
                            stringResource(
                                R.string.home_name_code_points,
                                nameCodePoints,
                                30,
                            )
                        )
                    },
                    isError = nameCodePoints > 30,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(stringResource(R.string.home_parent), style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { selectedParentId = null },
                    verticalAlignment = Alignment.CenterVertically
                    ) {
                    RadioButton(selected = selectedParentId == null, onClick = { selectedParentId = null })
                    Text(stringResource(R.string.home_top_level))
                }
                folderTree.forEach { node ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = (node.depth * 16).dp)
                            .clickable(enabled = node.depth < 9) { selectedParentId = node.folder.id },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = selectedParentId == node.folder.id,
                            onClick = { if (node.depth < 9) selectedParentId = node.folder.id },
                            enabled = node.depth < 9,
                        )
                        Icon(
                            folderIconOption(node.folder.iconName).icon,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = folderIconColor(node.folder.iconColor),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(node.folder.name)
                    }
                }
                FolderAppearancePicker(
                    selectedIconName = selectedIconName,
                    selectedIconColor = selectedIconColor,
                    onIconSelected = { selectedIconName = it },
                    onColorSelected = { selectedIconColor = it },
                )
            }
        },
        confirmButton = {
            LavaButton(
                onClick = { onAddFolder(trimmedName, selectedParentId, selectedIconName, selectedIconColor) },
                style = LavaButtonStyle.Text,
                enabled = trimmedName.isNotBlank() && nameCodePoints <= 30 && selectedParentDepth < 9,
            ) {
                Text(stringResource(R.string.home_create))
            }
        },
        dismissButton = {
            LavaButton(onClick = onDismiss, style = LavaButtonStyle.Text) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}
