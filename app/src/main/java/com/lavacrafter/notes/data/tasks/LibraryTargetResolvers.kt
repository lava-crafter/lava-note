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
                else -> TargetAvailability.ACTIVE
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
                else -> TargetAvailability.ACTIVE
            })
        }
    },
))
