package com.lavacrafter.notes.library

import com.lavacrafter.notes.data.NoteEntity

/** Size of the home "Recent" list; matches the stored open history. */
internal const val RECENT_NOTES_LIMIT = 20

/**
 * Home "Recent" contents (#163): notes from the open history, most recently opened first, then
 * recently created notes that were never opened, until [limit] is reached.
 *
 * [opened] may be in any order and may miss ids from [openedIds] (deleted or trashed notes);
 * those ids are skipped.
 */
internal fun recentNotesInOpenOrder(
    openedIds: List<Long>,
    opened: List<NoteEntity>,
    recentlyCreated: List<NoteEntity>,
    limit: Int = RECENT_NOTES_LIMIT,
): List<NoteEntity> {
    val openedById = opened.associateBy(NoteEntity::id)
    val inOpenOrder = openedIds.distinct().mapNotNull(openedById::get)
    val shown = inOpenOrder.mapTo(hashSetOf(), NoteEntity::id)
    return (inOpenOrder + recentlyCreated.filter { it.id !in shown }).take(limit)
}
