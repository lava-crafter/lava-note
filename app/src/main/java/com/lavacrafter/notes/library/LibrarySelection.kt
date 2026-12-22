// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import com.lavacrafter.notes.data.HomeLanding
import com.lavacrafter.notes.data.FolderEntity

/** Synthetic library selections; persisted folder ids are always non-negative. */
const val RECENT_FOLDER_ID = -1L
const val TRASH_FOLDER_ID = -2L
const val HOME_FOLDER_ID = -3L

/** Where a library screen starts, given by the destination that shows it. */
internal sealed interface LibraryRoot {
    /** The recent destination: Recent only, never another place. */
    data object Recent : LibraryRoot

    /** The home destination: Home Folder or All Notes, as the "default home" setting says. */
    data object Home : LibraryRoot

    /** A folder opened from a task. */
    data class Folder(val folderId: Long) : LibraryRoot
}

/** Where the home destination starts: All Notes for that setting, Home Folder for the others. */
internal fun HomeLanding.toHomeRootSelectionId(): Long? = when (this) {
    HomeLanding.ALL_NOTES -> null
    HomeLanding.HOME_FOLDER, HomeLanding.RECENT_NOTES -> HOME_FOLDER_ID
}

/** The synthetic root from which the current persisted-folder hierarchy was entered. */
internal enum class FolderRootScope(val selectionId: Long?) {
    HOME_FOLDER(HOME_FOLDER_ID),
    ALL_NOTES(null),
}

internal fun HomeLanding.toFolderRootScope(): FolderRootScope = when (this) {
    HomeLanding.ALL_NOTES -> FolderRootScope.ALL_NOTES
    HomeLanding.HOME_FOLDER, HomeLanding.RECENT_NOTES -> FolderRootScope.HOME_FOLDER
}

internal sealed interface LibraryBackNavigation {
    data class Select(val folderId: Long?) : LibraryBackNavigation

    data object Exit : LibraryBackNavigation

    data object Pending : LibraryBackNavigation
}

internal fun LibraryBackNavigation.handlesBackInLibrary(): Boolean = this is LibraryBackNavigation.Select

/**
 * Back inside the home library: up the folder hierarchy to the synthetic root it was entered from,
 * then to [rootSelectionId], where back leaves the library.
 */
internal fun libraryBackNavigation(
    selectedFolderId: Long?,
    folders: List<FolderEntity>,
    rootSelectionId: Long?,
    folderRootScope: FolderRootScope,
): LibraryBackNavigation {
    if (selectedFolderId == rootSelectionId) return LibraryBackNavigation.Exit

    if (selectedFolderId != null && selectedFolderId >= 0L) {
        val selectedNode = FolderHierarchy(folders)
            .orderedTree()
            .firstOrNull { node -> node.folder.id == selectedFolderId }
        val parentFolderId = selectedNode?.ancestorIds?.lastOrNull()
        return LibraryBackNavigation.Select(parentFolderId ?: folderRootScope.selectionId)
    }

    return LibraryBackNavigation.Select(rootSelectionId)
}
