// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.references

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import com.lavacrafter.notes.data.NoteDao

interface TargetChoiceSource {
    val kind: String
    fun observe(): Flow<List<ResolvedTarget>>
}
fun targetChoices(sources: List<TargetChoiceSource>): Flow<List<ResolvedTarget>> = if (sources.isEmpty()) flowOf(emptyList())
    else combine(sources.map { it.observe() }) { lists -> lists.flatMap { it }.filter { it.availability == TargetAvailability.ACTIVE } }

/** Only these current adapters know library storage; selectors consume registered identities, not a fixed enum. */
fun libraryTargetChoices(
    dao: NoteDao,
    /** Notes a PDF is still imported into, which are not offered. */
    importingNoteIds: Flow<Set<Long>> = flowOf(emptySet()),
): List<TargetChoiceSource> = listOf(
    object : TargetChoiceSource {
        override val kind = ObjectKinds.NOTE
        override fun observe() = combine(dao.getAllNotes(), importingNoteIds) { notes, importing ->
            notes.filterNot { it.id in importing }.map { ResolvedTarget(ObjectIdentity(kind, it.uuid), it.title, TargetAvailability.ACTIVE) }
        }
    },
    object : TargetChoiceSource {
        override val kind = ObjectKinds.FOLDER
        override fun observe() = dao.getAllFolders().map { folders -> folders.map { ResolvedTarget(ObjectIdentity(kind, it.uuid), it.name, TargetAvailability.ACTIVE) } }
    },
)
