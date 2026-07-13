package com.lavacrafter.notes

/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Work
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import com.lavacrafter.notes.data.FolderEntity

internal const val DEFAULT_FOLDER_ICON_NAME = "folder"
internal const val DEFAULT_FOLDER_ICON_COLOR = "#1976D2"

internal val FolderIconColors = listOf(
    "#1976D2", "#0288D1", "#00897B", "#43A047",
    "#F9A825", "#EF6C00", "#D32F2F", "#7B1FA2",
)

internal fun folderIconColor(value: String?): Color = runCatching {
    Color(android.graphics.Color.parseColor(value))
}.getOrDefault(Color(0xFF1976D2))

internal data class FolderIconOption(
    val name: String,
    val label: String,
    val icon: ImageVector,
)

internal val FolderIconOptions = listOf(
    FolderIconOption(DEFAULT_FOLDER_ICON_NAME, "Folder", Icons.Default.Folder),
    FolderIconOption("work", "Work", Icons.Default.Work),
    FolderIconOption("school", "School", Icons.Default.School),
    FolderIconOption("archive", "Archive", Icons.Default.Archive),
    FolderIconOption("star", "Star", Icons.Default.Star),
    FolderIconOption("book", "Book", Icons.Default.Book),
    FolderIconOption("edit", "Edit", Icons.Default.Edit),
    FolderIconOption("science", "Science", Icons.Default.Science),
    FolderIconOption("home", "Home", Icons.Default.Home),
    FolderIconOption("favorite", "Favorite", Icons.Default.Favorite),
)

internal fun folderIconOption(iconName: String?): FolderIconOption {
    return FolderIconOptions.firstOrNull { it.name == iconName } ?: FolderIconOptions.first()
}

internal data class FolderTreeNode(
    val folder: FolderEntity,
    val depth: Int,
)

internal fun buildFolderTree(folders: List<FolderEntity>): List<FolderTreeNode> {
    if (folders.isEmpty()) {
        return emptyList()
    }
    val childrenByParent = folders.groupBy { folder ->
        folder.parentId?.takeIf { parentId -> folders.any { it.id == parentId } }
    }
    val visited = linkedSetOf<Long>()
    val result = ArrayList<FolderTreeNode>(folders.size)

    fun appendChildren(parentId: Long?, depth: Int) {
        childrenByParent[parentId]
            .orEmpty()
            .sortedWith(compareBy<FolderEntity> { it.name.lowercase() }.thenBy { it.id })
            .forEach { folder ->
                if (!visited.add(folder.id)) {
                    return@forEach
                }
                result += FolderTreeNode(folder = folder, depth = depth)
                appendChildren(folder.id, depth + 1)
            }
    }

    appendChildren(parentId = null, depth = 0)
    folders
        .sortedWith(compareBy<FolderEntity> { it.name.lowercase() }.thenBy { it.id })
        .forEach { folder ->
            if (visited.add(folder.id)) {
                result += FolderTreeNode(folder = folder, depth = 0)
                appendChildren(folder.id, depth = 1)
            }
        }
    return result
}
