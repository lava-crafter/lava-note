package com.lavacrafter.notes

import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.PermanentDrawerSheet
import androidx.compose.material3.PermanentNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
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
                    modifier = Modifier.fillMaxWidth(0.9f).widthIn(max = drawerWidth)
                        .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)),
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
        var isExpanded by remember(isRail) { mutableStateOf(!isRail) }
        val motion = LocalLavaMotion.current
        val targetWidth = if (isExpanded) 300.dp else if (isRail) 96.dp else 80.dp
        val drawerWidth by animateDpAsState(
            targetValue = targetWidth,
            animationSpec = tween(motion.expressiveMillis),
            label = "homeSidebarWidth",
        )
        PermanentNavigationDrawer(
            drawerContent = {
                PermanentDrawerSheet(
                    modifier = Modifier.width(drawerWidth)
                        .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)),
                    drawerContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    AppSidebar(
                        folders = folders,
                        selectedFolderId = selectedFolderId,
                        isExpanded = isExpanded,
                        onFolderSelected = onFolderSelected,
                        onAddFolder = onAddFolder,
                        onSettingsClick = onSettingsClick,
                        onFolderLongClick = onFolderLongClick,
                    )
                }
            },
        ) {
            content { isExpanded = !isExpanded }
        }
    }
}
