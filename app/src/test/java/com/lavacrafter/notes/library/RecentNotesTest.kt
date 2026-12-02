// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import com.lavacrafter.notes.data.NoteEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class RecentNotesTest {
    private fun note(id: Long, createdAt: Long = id) = NoteEntity(id = id, title = "Note $id", createdAt = createdAt, folderId = null)

    @Test fun openedNotesComeFirstInOpenOrderWhateverTheQueryOrder() {
        val result = recentNotesInOpenOrder(listOf(3, 1, 2), listOf(note(1), note(2), note(3)))
        assertEquals(listOf(3L, 1L, 2L), result.map(NoteEntity::id))
    }

    @Test fun missingOrTrashedHistoryIdsAreSkipped() {
        val result = recentNotesInOpenOrder(listOf(9, 3, 3, 7, 1), listOf(note(1), note(3)))
        assertEquals(listOf(3L, 1L), result.map(NoteEntity::id))
    }

    @Test fun neverOpenedNotesFollowNewestFirstWithoutDuplicates() {
        val candidates = listOf(note(4), note(2), note(6), note(5), note(7, createdAt = 6))
        val result = recentNotesInOpenOrder(listOf(2, 5), candidates)
        assertEquals(listOf(2L, 5L, 7L, 6L, 4L), result.map(NoteEntity::id))
    }

    @Test fun emptyHistoryFallsBackToNewestCreated() {
        val created = (11L..30L).map { note(it) }
        assertEquals((30L downTo 11L).toList(), recentNotesInOpenOrder(emptyList(), created).map(NoteEntity::id))
    }

    @Test fun deadHistoryIdsDoNotUseUpVisibleSlots() {
        // Ten recently opened notes were then deleted; the 20 opened before them still fill Recent.
        val history = (130L downTo 101L).toList()
        val alive = (101L..120L).map { note(it) } + (1L..5L).map { note(it) }
        val result = recentNotesInOpenOrder(history, alive)
        assertEquals((120L downTo 101L).toList(), result.map(NoteEntity::id))
    }

    @Test fun resultIsBoundedByTheLimit() {
        val candidates = (1L..15L).map { note(it) } + (81L..100L).map { note(it) }
        val result = recentNotesInOpenOrder((15L downTo 1L).toList(), candidates)
        assertEquals(RECENT_NOTES_LIMIT, result.size)
        assertEquals((15L downTo 1L).toList() + (100L downTo 96L).toList(), result.map(NoteEntity::id))
    }
}
