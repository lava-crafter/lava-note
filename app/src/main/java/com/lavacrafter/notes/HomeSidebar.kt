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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberDrawerState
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.ui.adaptive.LavaNavigationLayout
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.design.LocalLavaMotion
import kotlinx.coroutines.launch

/**
 * The home library's folder pane beside [content]: a drawer below 600dp, a pane that floats over
 * the content from the menu button at 600–840dp, and a permanent pane from 840dp. The top-level
 * navigation is outside, around the whole screen.
 */
@Composable
fun HomeSidebar(
    folders: List<FolderEntity>,
    selectedFolderId: Long?,
    windowClass: LavaWindowClass,
    onFolderSelected: (Long?) -> Unit,
    onAddFolder: (String, Long?, String, String) -> Unit,
    onFolderLongClick: (FolderEntity) -> Unit,
    showAllNotes: Boolean = false,
    content: @Composable (onToggleSidebar: (() -> Unit)?) -> Unit,
) {
    var collapsedFolderIds by remember { mutableStateOf(emptySet<Long>()) }
    val currentFolderIds = remember(folders) { folders.mapTo(hashSetOf(), FolderEntity::id) }
    LaunchedEffect(currentFolderIds) {
        collapsedFolderIds = collapsedFolderIds.intersect(currentFolderIds)
    }

    @Composable
    fun Pane(onSelected: (Long?) -> Unit, onLongClick: (FolderEntity) -> Unit) = FolderPane(
        folders = folders,
        selectedFolderId = selectedFolderId,
        collapsedFolderIds = collapsedFolderIds,
        onCollapsedFolderIdsChange = { collapsedFolderIds = it },
        onFolderSelected = onSelected,
        onAddFolder = onAddFolder,
        onFolderLongClick = onLongClick,
        showAllNotes = showAllNotes,
    )

    when (windowClass.navigation) {
        LavaNavigationLayout.MODAL -> {
            val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
            val scope = rememberCoroutineScope()
            val focusManager = LocalFocusManager.current
            // Also when it is swiped in: the keyboard would stay over the lower folders.
            LaunchedEffect(drawerState.targetValue) {
                if (drawerState.targetValue == DrawerValue.Open) focusManager.clearFocus()
            }
            val drawerWidth = (LocalConfiguration.current.screenWidthDp.dp * 0.9f).coerceAtMost(320.dp)
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    ModalDrawerSheet(
                        modifier = Modifier.fillMaxWidth(0.9f).widthIn(max = drawerWidth).testTag("home-folder-drawer"),
                        drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Pane(
                            onSelected = { folderId ->
                                onFolderSelected(folderId)
                                scope.launch { drawerState.close() }
                            },
                            onLongClick = { folder ->
                                onFolderLongClick(folder)
                                scope.launch { drawerState.close() }
                            },
                        )
                    }
                },
            ) {
                content { scope.launch { drawerState.open() } }
            }
        }
        LavaNavigationLayout.RAIL -> {
            var isFolderPaneExpanded by remember { mutableStateOf(false) }
            val motion = LocalLavaMotion.current
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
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
                    enter = expandHorizontally(animationSpec = motion.defaultSpatial()) + fadeIn(motion.defaultEffects()),
                    exit = shrinkHorizontally(animationSpec = motion.fastSpatial()) + fadeOut(motion.fastEffects()),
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
                        Pane(onSelected = onFolderSelected, onLongClick = onFolderLongClick)
                        VerticalDivider(
                            modifier = Modifier.align(Alignment.CenterEnd),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                        )
                    }
                }
            }
        }
        LavaNavigationLayout.PERMANENT -> Row(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .width(300.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .testTag("home-folder-pane"),
            ) {
                Pane(onSelected = onFolderSelected, onLongClick = onFolderLongClick)
            }
            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                content(null)
            }
        }
    }
}
