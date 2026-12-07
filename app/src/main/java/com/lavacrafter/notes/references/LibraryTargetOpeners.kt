// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.references

import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.workspace.OpenNoteResult
import com.lavacrafter.notes.workspace.WorkspaceViewModel

/** UI-scoped current adapters. Navigation/back-stack ownership remains with the parent screen. */
fun libraryTargetOpeners(
    resolvers: TargetResolvers,
    dao: NoteDao,
    workspace: WorkspaceViewModel,
    showWorkspace: () -> Unit,
    showFolder: (Long) -> Unit,
): TargetOpeners = TargetOpeners(resolvers, listOf(
    object : TargetOpener {
        override val kind = ObjectKinds.NOTE
        override suspend fun open(target: ResolvedTarget) {
            val id = requireNotNull(dao.getNoteByUuid(target.identity.id)) { "Note is unavailable" }.id
            val result = if (workspace.managerState.value.activeWorkspaceId == null) workspace.openStandaloneNote(id)
                else workspace.openNote(id)
            when (result) {
                OpenNoteResult.Opened, OpenNoteResult.Activated -> showWorkspace()
                OpenNoteResult.Unavailable -> error("Note is unavailable")
                OpenNoteResult.MaxDocuments -> error("Maximum open notes reached")
            }
        }
    },
    object : TargetOpener {
        override val kind = ObjectKinds.FOLDER
        override suspend fun open(target: ResolvedTarget) {
            showFolder(requireNotNull(dao.getFolderByUuid(target.identity.id)) { "Folder is unavailable" }.id)
        }
    },
))
