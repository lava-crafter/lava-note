// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Note
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.PermanentDrawerSheet
import androidx.compose.material3.PermanentNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberDrawerState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.library.RECENT_FOLDER_ID
import com.lavacrafter.notes.library.TRASH_FOLDER_ID
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.ui.adaptive.LavaNavigationLayout
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.design.LocalLavaMotion
import kotlinx.coroutines.launch

@Composable
fun HomeSidebar(
    folders: List<FolderEntity>,
    selectedFolderId: Long?,
    windowClass: LavaWindowClass,
    onFolderSelected: (Long?) -> Unit,
    onAddFolder: (String, Long?, String, String) -> Unit,
    onFolderLongClick: (FolderEntity) -> Unit,
    onSettingsClick: () -> Unit,
    onTasksClick: () -> Unit = {},
    content: @Composable (onToggleSidebar: () -> Unit) -> Unit,
) {
    if (windowClass.navigation == LavaNavigationLayout.MODAL) {
        val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
        val scope = rememberCoroutineScope()
        val drawerWidth = (LocalConfiguration.current.screenWidthDp.dp * 0.9f).coerceAtMost(320.dp)
        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                ModalDrawerSheet(
                    modifier = Modifier.fillMaxWidth(0.9f).widthIn(max = drawerWidth),
                    drawerContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    AppSidebar(
                        folders = folders,
                        selectedFolderId = selectedFolderId,
                        isExpanded = true,
                        onFolderSelected = { folderId ->
                            onFolderSelected(folderId)
                            scope.launch { drawerState.close() }
                        },
                        onAddFolder = onAddFolder,
                        onSettingsClick = onSettingsClick,
                        onTasksClick = onTasksClick,
                        onFolderLongClick = { folder ->
                            onFolderLongClick(folder)
                            scope.launch { drawerState.close() }
                        },
                    )
                }
            },
        ) {
            content { scope.launch { drawerState.open() } }
        }
    } else {
        val isRail = windowClass.navigation == LavaNavigationLayout.RAIL
        var isFolderPaneExpanded by remember(isRail) { mutableStateOf(!isRail) }
        var collapsedFolderIds by remember { mutableStateOf(emptySet<Long>()) }
        val currentFolderIds = remember(folders) { folders.mapTo(hashSetOf(), FolderEntity::id) }
        LaunchedEffect(currentFolderIds) {
            collapsedFolderIds = collapsedFolderIds.intersect(currentFolderIds)
        }
        val motion = LocalLavaMotion.current
        if (isRail) {
            Row(modifier = Modifier.fillMaxSize()) {
                HomeNavigationRail(
                    selectedFolderId = selectedFolderId,
                    onFolderSelected = onFolderSelected,
                    onSettingsClick = onSettingsClick,
                    onTasksClick = onTasksClick,
                )
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                ) {
                    content { isFolderPaneExpanded = !isFolderPaneExpanded }
                    val folderPaneWidth = maxWidth.coerceAtMost(300.dp)

                    if (isFolderPaneExpanded) {
                        Row(modifier = Modifier.fillMaxSize()) {
                            Spacer(modifier = Modifier.width(folderPaneWidth))
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f))
                                    .clickable { isFolderPaneExpanded = false }
                                    .testTag("home-folder-pane-scrim"),
                            )
                        }
                    }
                    androidx.compose.animation.AnimatedVisibility(
                        visible = isFolderPaneExpanded,
                        enter = expandHorizontally(animationSpec = tween(motion.expressiveMillis)) + fadeIn(),
                        exit = shrinkHorizontally(animationSpec = tween(motion.expressiveMillis)) + fadeOut(),
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .width(folderPaneWidth)
                            .fillMaxHeight(),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                .testTag("home-folder-pane"),
                        ) {
                            FolderPane(
                                folders = folders,
                                selectedFolderId = selectedFolderId,
                                collapsedFolderIds = collapsedFolderIds,
                                onCollapsedFolderIdsChange = { collapsedFolderIds = it },
                                onFolderSelected = onFolderSelected,
                                onAddFolder = onAddFolder,
                                onFolderLongClick = onFolderLongClick,
                            )
                            VerticalDivider(
                                modifier = Modifier.align(Alignment.CenterEnd),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                            )
                        }
                    }
                }
            }
        } else {
            Row(modifier = Modifier.fillMaxSize()) {
                HomeNavigationRail(
                    selectedFolderId = selectedFolderId,
                    onFolderSelected = onFolderSelected,
                    onSettingsClick = onSettingsClick,
                    onTasksClick = onTasksClick,
                )
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                Box(
                    modifier = Modifier
                        .width(300.dp)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.surfaceContainerLow),
                ) {
                    FolderPane(
                        folders = folders,
                        selectedFolderId = selectedFolderId,
                        collapsedFolderIds = collapsedFolderIds,
                        onCollapsedFolderIdsChange = { collapsedFolderIds = it },
                        onFolderSelected = onFolderSelected,
                        onAddFolder = onAddFolder,
                        onFolderLongClick = onFolderLongClick,
                    )
                }
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                ) {
                    content {}
                }
            }
        }
    }
}

@Composable
private fun HomeNavigationRail(
    selectedFolderId: Long?,
    onFolderSelected: (Long?) -> Unit,
    onSettingsClick: () -> Unit,
    onTasksClick: () -> Unit,
) {
    NavigationRail(
        modifier = Modifier.fillMaxHeight(),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        header = {
            // TODO: Replace the Note placeholder with the official app logo when it is available.
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Note,
                contentDescription = null,
                modifier = Modifier.padding(vertical = 20.dp),
            )
        },
    ) {
        HomeRailItem(
            labelRes = R.string.task_entry_title,
            icon = { Icon(Icons.Default.Schedule, contentDescription = null) },
            selected = false,
            onClick = onTasksClick,
        )
        HomeRailItem(
            labelRes = R.string.home_folder,
            icon = { Icon(Icons.Default.Home, contentDescription = null) },
            selected = selectedFolderId == HOME_FOLDER_ID,
            onClick = { onFolderSelected(HOME_FOLDER_ID) },
            modifier = Modifier.automationTag(AutomationTags.homeFolder),
        )
        HomeRailItem(
            labelRes = R.string.home_all_notes,
            icon = { Icon(Icons.AutoMirrored.Filled.Note, contentDescription = null) },
            selected = selectedFolderId == null,
            onClick = { onFolderSelected(null) },
            modifier = Modifier.automationTag(AutomationTags.homeAllNotes),
        )
        HomeRailItem(
            labelRes = R.string.home_recent,
            icon = { Icon(Icons.Default.Schedule, contentDescription = null) },
            selected = selectedFolderId == RECENT_FOLDER_ID,
            onClick = { onFolderSelected(RECENT_FOLDER_ID) },
            modifier = Modifier.automationTag(AutomationTags.homeRecent),
        )
        HomeRailItem(
            labelRes = R.string.home_trash,
            icon = { Icon(Icons.Default.Delete, contentDescription = null) },
            selected = selectedFolderId == TRASH_FOLDER_ID,
            onClick = { onFolderSelected(TRASH_FOLDER_ID) },
        )
        Spacer(modifier = Modifier.weight(1f))
        HomeRailItem(
            labelRes = R.string.settings_title,
            icon = { Icon(Icons.Default.Settings, contentDescription = null) },
            selected = false,
            onClick = onSettingsClick,
            modifier = Modifier.automationTag(AutomationTags.homeSettings),
        )
    }
}

@Composable
private fun HomeRailItem(
    labelRes: Int,
    icon: @Composable () -> Unit,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    NavigationRailItem(
        selected = selected,
        onClick = onClick,
        icon = icon,
        label = { Text(stringResource(labelRes)) },
        alwaysShowLabel = true,
        modifier = modifier,
    )
}
