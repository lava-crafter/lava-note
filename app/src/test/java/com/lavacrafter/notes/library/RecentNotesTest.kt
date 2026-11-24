package com.lavacrafter.notes.library

import com.lavacrafter.notes.data.NoteEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class RecentNotesTest {
    private fun note(id: Long) = NoteEntity(id = id, title = "Note $id", createdAt = id, folderId = null)

    @Test fun openedNotesComeFirstInOpenOrderWhateverTheQueryOrder() {
        val result = recentNotesInOpenOrder(listOf(3, 1, 2), listOf(note(1), note(2), note(3)), emptyList())
        assertEquals(listOf(3L, 1L, 2L), result.map(NoteEntity::id))
    }

    @Test fun missingOrTrashedHistoryIdsAreSkipped() {
        val result = recentNotesInOpenOrder(listOf(9, 3, 3, 7, 1), listOf(note(1), note(3)), emptyList())
        assertEquals(listOf(3L, 1L), result.map(NoteEntity::id))
    }

    @Test fun neverOpenedRecentlyCreatedNotesFillTheRestWithoutDuplicates() {
        val result = recentNotesInOpenOrder(listOf(2, 5), listOf(note(2), note(5)), listOf(note(6), note(5), note(4), note(2)))
        assertEquals(listOf(2L, 5L, 6L, 4L), result.map(NoteEntity::id))
    }

    @Test fun emptyHistoryFallsBackToRecentlyCreated() {
        val created = (30L downTo 11L).map(::note)
        assertEquals(created, recentNotesInOpenOrder(emptyList(), emptyList(), created))
    }

    @Test fun resultIsBoundedByTheLimit() {
        val opened = (1L..15L).map(::note)
        val result = recentNotesInOpenOrder((15L downTo 1L).toList(), opened, (100L downTo 81L).map(::note))
        assertEquals(RECENT_NOTES_LIMIT, result.size)
        assertEquals((15L downTo 1L).toList() + (100L downTo 96L).toList(), result.map(NoteEntity::id))
    }
}
