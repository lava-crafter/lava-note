// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import com.lavacrafter.notes.data.NoteEntity

/** Size of the home "Recent" list. */
internal const val RECENT_NOTES_LIMIT = 20

/**
 * Stored open-history length. Longer than [RECENT_NOTES_LIMIT] because readers drop deleted and
 * trashed notes before taking their limit, so dead ids must not use up the visible slots (#163).
 */
internal const val RECENT_OPENED_HISTORY_LIMIT = 100

/**
 * Home "Recent" contents (#163): notes from the open history, most recently opened first, then
 * the newest notes that were never opened, until [limit] is reached.
 *
 * [candidates] is the unordered result of `NoteDao.observeRecentCandidates`. History ids with no
 * active candidate (deleted or trashed notes) are skipped.
 */
internal fun recentNotesInOpenOrder(
    openedIds: List<Long>,
    candidates: List<NoteEntity>,
    limit: Int = RECENT_NOTES_LIMIT,
): List<NoteEntity> {
    val candidatesById = candidates.associateBy(NoteEntity::id)
    val inOpenOrder = openedIds.distinct().mapNotNull(candidatesById::get)
    val shown = inOpenOrder.mapTo(hashSetOf(), NoteEntity::id)
    val neverOpened = candidates.filter { it.id !in shown }
        .sortedWith(compareByDescending(NoteEntity::createdAt).thenByDescending(NoteEntity::id))
    return (inOpenOrder + neverOpened).take(limit)
}
