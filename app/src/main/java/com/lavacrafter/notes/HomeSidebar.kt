// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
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
import com.lavacrafter.notes.library.ui.LibraryDragState
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import kotlinx.coroutines.launch

/**
 * The home library's folder pane beside [content]: a drawer below 600dp, a card that floats over the
 * content from the menu button at 600–840dp, and from 840dp a pane beside it that the same button hides
 * and shows ([paneShown], null while that is not known yet). The top-level navigation is outside,
 * around the whole screen.
 */
@Composable
internal fun HomeSidebar(
    folders: List<FolderEntity>,
    selectedFolderId: Long?,
    windowClass: LavaWindowClass,
    expandedFolderIds: Set<Long>?,
    onFolderExpandedChange: (Long, Boolean) -> Unit,
    paneShown: Boolean?,
    onPaneShownChange: (Boolean) -> Unit,
    onFolderSelected: (Long?) -> Unit,
    showAllNotes: Boolean = false,
    /** Another number each time a folder is opened, also when it is the open one. */
    opening: Int = 0,
    /** What the menu of a folder in the tree offers. */
    folderActions: @Composable (FolderEntity) -> List<LavaContextAction> = { emptyList() },
    drag: LibraryDragState? = null,
    content: @Composable (onToggleSidebar: (() -> Unit)?) -> Unit,
) {
    // The pane comes and goes; where it was scrolled to stays.
    val position = rememberFolderTreePosition(expandedFolderIds != null)

    @Composable
    fun Pane(
        onSelected: (Long?) -> Unit,
        modifier: Modifier = Modifier,
        actions: @Composable (FolderEntity) -> List<LavaContextAction> = folderActions,
        onDropped: () -> Unit = {},
    ) = FolderPane(
        folders = folders,
        selectedFolderId = selectedFolderId,
        expandedFolderIds = expandedFolderIds,
        onFolderExpandedChange = onFolderExpandedChange,
        onFolderSelected = onSelected,
        modifier = modifier,
        showAllNotes = showAllNotes,
        opening = opening,
        position = position,
        folderActions = actions,
        drag = drag,
        coversContent = windowClass.navigation != LavaNavigationLayout.PERMANENT,
        onDropped = onDropped,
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
                            // The drawer would stay over what the action opens or changes.
                            actions = { folder ->
                                folderActions(folder).map { action ->
                                    action.copy(onClick = { action.onClick(); scope.launch { drawerState.close() } })
                                }
                            },
                            onDropped = { scope.launch { drawerState.close() } },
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
                if (isFolderPaneExpanded) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f))
                            .clickable { isFolderPaneExpanded = false }
                            .testTag("home-folder-pane-scrim"),
                    )
                }
                androidx.compose.animation.AnimatedVisibility(
                    visible = isFolderPaneExpanded,
                    enter = slideInHorizontally(motion.defaultSpatial()) { -it } + fadeIn(motion.defaultEffects()),
                    exit = slideOutHorizontally(motion.fastSpatial()) { -it } + fadeOut(motion.fastEffects()),
                    modifier = Modifier.align(Alignment.CenterStart),
                ) {
                    Surface(
                        modifier = Modifier
                            .windowInsetsPadding(
                                WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Vertical),
                            )
                            .padding(12.dp)
                            .width(FolderPaneWidth.coerceAtMost(this@BoxWithConstraints.maxWidth - 24.dp))
                            .fillMaxHeight()
                            .testTag("home-folder-pane"),
                        shape = MaterialTheme.shapes.extraLarge,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shadowElevation = 6.dp,
                    ) {
                        Pane(
                            onSelected = onFolderSelected,
                            // As in the drawer: what the action opens or tells of is behind the pane.
                            actions = { folder ->
                                folderActions(folder).map { action ->
                                    action.copy(onClick = { action.onClick(); isFolderPaneExpanded = false })
                                }
                            },
                            onDropped = { isFolderPaneExpanded = false },
                        )
                    }
                }
            }
        }
        LavaNavigationLayout.PERMANENT -> Row(modifier = Modifier.fillMaxSize()) {
            if (paneShown == true) {
                Pane(
                    onSelected = onFolderSelected,
                    modifier = Modifier
                        .width(FolderPaneWidth)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .testTag("home-folder-pane"),
                )
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                content { onPaneShownChange(paneShown != true) }
            }
        }
    }
}

private val FolderPaneWidth = 260.dp
