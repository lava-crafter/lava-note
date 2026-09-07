package com.lavacrafter.notes.library

import com.lavacrafter.notes.data.HomeLanding
import com.lavacrafter.notes.data.FolderEntity

/** Synthetic library selections; persisted folder ids are always non-negative. */
const val RECENT_FOLDER_ID = -1L
const val TRASH_FOLDER_ID = -2L
const val HOME_FOLDER_ID = -3L

internal fun HomeLanding.toLibrarySelectionId(): Long? = when (this) {
    HomeLanding.HOME_FOLDER -> HOME_FOLDER_ID
    HomeLanding.ALL_NOTES -> null
    HomeLanding.RECENT_NOTES -> RECENT_FOLDER_ID
}

internal sealed interface LibraryBackNavigation {
    data class Select(val folderId: Long?) : LibraryBackNavigation

    data object Exit : LibraryBackNavigation

    data object Pending : LibraryBackNavigation
}

internal fun libraryBackNavigation(
    selectedFolderId: Long?,
    folders: List<FolderEntity>,
    landing: HomeLanding,
): LibraryBackNavigation {
    val landingSelectionId = landing.toLibrarySelectionId()
    if (selectedFolderId == landingSelectionId) return LibraryBackNavigation.Exit

    if (selectedFolderId != null && selectedFolderId >= 0L) {
        val selectedNode = FolderHierarchy(folders)
            .orderedTree()
            .firstOrNull { node -> node.folder.id == selectedFolderId }
        val parentFolderId = selectedNode?.ancestorIds?.lastOrNull()
        return LibraryBackNavigation.Select(parentFolderId ?: landingSelectionId)
    }

    return LibraryBackNavigation.Select(landingSelectionId)
}
