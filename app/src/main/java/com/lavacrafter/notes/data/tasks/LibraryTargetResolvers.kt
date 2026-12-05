// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.tasks

import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.references.*

/** Only the library adapters know how note/folder identities and lifecycle are represented. */
fun libraryTargetResolvers(dao: NoteDao): TargetResolvers = TargetResolvers(listOf(
    object : TargetResolver {
        override val kind = ObjectKinds.NOTE
        override suspend fun resolve(identity: ObjectIdentity): ResolvedTarget {
            require(identity.kind == kind)
            val note = dao.getNoteByUuid(identity.id)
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
            val folder = dao.getFolderByUuid(identity.id)
            return ResolvedTarget(identity, folder?.name, when {
                folder == null -> TargetAvailability.MISSING
                folder.deletedAt != null -> TargetAvailability.IN_TRASH
                else -> folderAvailability(dao, folder.id)
            })
        }
    },
    LegacyLibraryTargetResolver(ObjectKinds.LEGACY_NOTE),
    LegacyLibraryTargetResolver(ObjectKinds.LEGACY_FOLDER),
))

/**
 * The upgrade rewrote every legacy reference whose object existed, so one left over is missing, and stays missing:
 * the ID is not looked up again.
 */
private class LegacyLibraryTargetResolver(override val kind: String) : TargetResolver {
    override suspend fun resolve(identity: ObjectIdentity): ResolvedTarget {
        require(identity.kind == kind)
        return ResolvedTarget(identity, null, TargetAvailability.MISSING)
    }
}

/** The current identity of the note with local ID [noteId], or null when there is no such note. */
suspend fun NoteDao.noteIdentity(noteId: Long): ObjectIdentity? =
    getNoteUuid(noteId)?.let { ObjectIdentity(ObjectKinds.NOTE, it) }

/** The current identity of the folder with local ID [folderId], or null when there is no such folder. */
suspend fun NoteDao.folderIdentity(folderId: Long): ObjectIdentity? =
    getFolderUuid(folderId)?.let { ObjectIdentity(ObjectKinds.FOLDER, it) }

/**
 * Rewrites a legacy (`note.v1` / `folder.v1`) identity to the current one when its object still exists, as the
 * database upgrade did for stored references; anything else is returned unchanged. For identities that were kept
 * outside Room, such as task editor drafts.
 */
suspend fun NoteDao.upgradeLegacyIdentity(identity: ObjectIdentity): ObjectIdentity {
    val localId = identity.id.toLongOrNull() ?: return identity
    return when (identity.kind) {
        ObjectKinds.LEGACY_NOTE -> noteIdentity(localId)
        ObjectKinds.LEGACY_FOLDER -> folderIdentity(localId)
        else -> null
    } ?: identity
}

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
