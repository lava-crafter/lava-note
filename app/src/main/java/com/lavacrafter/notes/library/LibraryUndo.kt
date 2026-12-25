// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

/** What one move or one move to Trash changed, so that [LibraryRepository.undo] can take it back. */
sealed interface LibraryUndo {
    /** The notes, each with the folder it came from (null for the top level), and where they all went. */
    data class NotesMoved(val from: Map<Long, Long?>, val to: Long?) : LibraryUndo

    data class NotesTrashed(val noteIds: Set<Long>, val deletedAt: Long) : LibraryUndo

    data class FolderMoved(val folderId: Long, val from: Long?, val to: Long?) : LibraryUndo

    /** The folder with everything that was deleted together with it. */
    data class FolderTrashed(val folderId: Long, val batchId: String) : LibraryUndo
}

sealed interface FolderMoveResult {
    data class Moved(val undo: LibraryUndo.FolderMoved) : FolderMoveResult

    /** It is there already, or the folder or its destination is gone. */
    data object Unchanged : FolderMoveResult

    /** The destination is inside the folder, or the tree would get deeper than [MAX_FOLDER_DEPTH]. */
    data object NotAllowed : FolderMoveResult
}

sealed interface FolderAddResult {
    data class Added(val folderId: Long) : FolderAddResult

    /** The tree would get deeper than [MAX_FOLDER_DEPTH]. */
    data object TooDeep : FolderAddResult

    data object InvalidName : FolderAddResult
}

/** The folders that went to Trash together. */
data class TrashedFolder(val folderIds: Set<Long>, val undo: LibraryUndo.FolderTrashed)
