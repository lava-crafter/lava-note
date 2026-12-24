// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Architecture
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Biotech
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Engineering
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Functions
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.HistoryEdu
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MedicalServices
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.SportsSoccer
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Work
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.library.DEFAULT_FOLDER_ICON_COLOR
import com.lavacrafter.notes.library.DEFAULT_FOLDER_ICON_NAME
import com.lavacrafter.notes.library.FolderHierarchy
import com.lavacrafter.notes.library.MAX_FOLDER_DEPTH

internal val FolderIconColors = listOf(
    "#1976D2", "#0288D1", "#00897B", "#43A047",
    "#F9A825", "#EF6C00", "#D32F2F", "#7B1FA2",
)

internal fun folderIconColor(value: String?): Color = runCatching {
    Color(android.graphics.Color.parseColor(value))
}.getOrDefault(Color(0xFF1976D2))

internal data class FolderIconOption(
    val name: String,
    @get:StringRes val label: Int,
    val icon: ImageVector,
)

internal val FolderIconOptions = listOf(
    FolderIconOption(DEFAULT_FOLDER_ICON_NAME, R.string.home_folder_icon_folder, Icons.Default.Folder),
    FolderIconOption("work", R.string.home_folder_icon_work, Icons.Default.Work),
    FolderIconOption("school", R.string.home_folder_icon_school, Icons.Default.School),
    FolderIconOption("archive", R.string.home_folder_icon_archive, Icons.Default.Archive),
    FolderIconOption("star", R.string.home_folder_icon_star, Icons.Default.Star),
    FolderIconOption("book", R.string.home_folder_icon_book, Icons.Default.Book),
    FolderIconOption("edit", R.string.home_folder_icon_edit, Icons.Default.Edit),
    FolderIconOption("science", R.string.home_folder_icon_science, Icons.Default.Science),
    FolderIconOption("home", R.string.home_folder_icon_home, Icons.Default.Home),
    FolderIconOption("favorite", R.string.home_folder_icon_favorite, Icons.Default.Favorite),
    FolderIconOption("math", R.string.home_folder_icon_math, Icons.Default.Calculate),
    FolderIconOption("biology", R.string.home_folder_icon_biology, Icons.Default.Biotech),
    FolderIconOption("physics", R.string.home_folder_icon_physics, Icons.Default.Functions),
    FolderIconOption("history", R.string.home_folder_icon_history, Icons.Default.HistoryEdu),
    FolderIconOption("geography", R.string.home_folder_icon_geography, Icons.Default.Public),
    FolderIconOption("language", R.string.home_folder_icon_language, Icons.Default.Translate),
    FolderIconOption("literature", R.string.home_folder_icon_literature, Icons.AutoMirrored.Filled.MenuBook),
    FolderIconOption("computer", R.string.home_folder_icon_computer, Icons.Default.Computer),
    FolderIconOption("engineering", R.string.home_folder_icon_engineering, Icons.Default.Engineering),
    FolderIconOption("architecture", R.string.home_folder_icon_architecture, Icons.Default.Architecture),
    FolderIconOption("art", R.string.home_folder_icon_art, Icons.Default.Brush),
    FolderIconOption("music", R.string.home_folder_icon_music, Icons.Default.MusicNote),
    FolderIconOption("sports", R.string.home_folder_icon_sports, Icons.Default.SportsSoccer),
    FolderIconOption("medicine", R.string.home_folder_icon_medicine, Icons.Default.MedicalServices),
    FolderIconOption("psychology", R.string.home_folder_icon_psychology, Icons.Default.Psychology),
)

internal fun folderIconOption(iconName: String?): FolderIconOption {
    return FolderIconOptions.firstOrNull { it.name == iconName } ?: FolderIconOptions.first()
}

internal data class FolderTreeNode(
    val folder: FolderEntity,
    val depth: Int,
)

internal data class SidebarFolderTreeNode(
    val folder: FolderEntity,
    val depth: Int,
    val hasChildren: Boolean,
    val ancestorIds: List<Long>,
)

internal fun buildFolderTree(folders: List<FolderEntity>): List<FolderTreeNode> {
    return FolderHierarchy(folders).orderedTree().map { node ->
        FolderTreeNode(folder = node.folder, depth = node.depth)
    }
}


internal fun buildMoveFolderTargets(
    folders: List<FolderEntity>,
    sourceFolderId: Long,
): List<FolderTreeNode> {
    val hierarchy = FolderHierarchy(folders)
    return hierarchy.orderedTree()
        .asSequence()
        .filter { node ->
            !hierarchy.isSelfOrDescendant(sourceFolderId, node.folder.id) &&
                !hierarchy.wouldExceedDepthLimit(
                    folderId = sourceFolderId,
                    targetParentId = node.folder.id,
                    maxDepth = MAX_FOLDER_DEPTH,
                )
        }
        .map { node -> FolderTreeNode(folder = node.folder, depth = node.depth) }
        .toList()
}

/** The rows the folder tree shows: a folder is listed when every folder above it is expanded. */
internal fun buildSidebarFolderTree(
    folders: List<FolderEntity>,
    expandedFolderIds: Set<Long>,
): List<SidebarFolderTreeNode> {
    return FolderHierarchy(folders).orderedTree()
        .asSequence()
        .filter { node -> expandedFolderIds.containsAll(node.ancestorIds) }
        .map { node ->
            SidebarFolderTreeNode(
                folder = node.folder,
                depth = node.depth,
                hasChildren = node.hasChildren,
                ancestorIds = node.ancestorIds,
            )
        }
        .toList()
}

/**
 * How many of the guide lines of the row at [index], counted from the top level, lead to the row at
 * [selectedIndex].
 */
internal fun selectedGuideLevels(tree: List<SidebarFolderTreeNode>, index: Int, selectedIndex: Int): Int {
    if (selectedIndex < 0 || index > selectedIndex) return 0
    return tree[index].ancestorIds.zip(tree[selectedIndex].ancestorIds).takeWhile { (own, selected) -> own == selected }.size
}
