// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.tasks

import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.references.*

/** Only the library adapters know how note/folder IDs and lifecycle are represented. */
fun libraryTargetResolvers(dao: NoteDao): TargetResolvers = TargetResolvers(listOf(
    object : TargetResolver {
        override val kind = ObjectKinds.NOTE
        override suspend fun resolve(identity: ObjectIdentity): ResolvedTarget {
            require(identity.kind == kind)
            val note = identity.id.toLongOrNull()?.let { dao.getNoteById(it) }
            return ResolvedTarget(identity, note?.title, when {
                note == null -> TargetAvailability.MISSING
                note.deletedAt != null -> TargetAvailability.IN_TRASH
                else -> folderAvailability(dao, note.folderId)
            })
        }
    },
    object : TargetResolver {
        override val kind = ObjectKinds.FOLDER
        override suspend fun resolve(identity: ObjectIdentity): ResolvedTarget {
            require(identity.kind == kind)
            val folder = identity.id.toLongOrNull()?.let { dao.getFolderById(it) }
            return ResolvedTarget(identity, folder?.name, when {
                folder == null -> TargetAvailability.MISSING
                folder.deletedAt != null -> TargetAvailability.IN_TRASH
                else -> folderAvailability(dao, folder.id)
            })
        }
    },
))

private suspend fun folderAvailability(dao: NoteDao, folderId: Long?): TargetAvailability {
    val seen = hashSetOf<Long>()
    var id = folderId
    while (id != null) {
        if (!seen.add(id) || seen.size > com.lavacrafter.notes.library.MAX_FOLDER_DEPTH) return TargetAvailability.MISSING
        val folder = dao.getFolderById(id) ?: return TargetAvailability.MISSING
        if (folder.deletedAt != null) return TargetAvailability.IN_TRASH
        id = folder.parentId
    }
    return TargetAvailability.ACTIVE
}
