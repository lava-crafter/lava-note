// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import androidx.room.Room
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotePreviewPublicationTest {
    private lateinit var database: AppDatabase
    private lateinit var noteDao: NoteDao
    private var noteId: Long = 0L

    @Before
    fun setUp() = runBlocking {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        noteDao = database.noteDao()
        noteId = noteDao.insertNote(NoteEntity(title = "Preview", folderId = null))
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun repeatedGeneratedPublicationIncrementsRevisionForCanonicalPath() = runBlocking {
        val result = NotePreviewGenerationResult.Generated("/notes/$noteId/preview.png")

        noteDao.publishPreview(noteId, result)
        noteDao.publishPreview(noteId, result)

        val note = requireNotNull(noteDao.getNoteById(noteId))
        assertEquals(result.path, note.previewPath)
        assertEquals(2L, note.previewRevision)
    }

    @Test
    fun failedPublicationDoesNotChangeVisiblePreview() = runBlocking {
        noteDao.publishPreview(noteId, NotePreviewGenerationResult.Generated("existing.png"))

        noteDao.publishPreview(noteId, NotePreviewGenerationResult.Failed(IllegalStateException("render")))

        val note = requireNotNull(noteDao.getNoteById(noteId))
        assertEquals("existing.png", note.previewPath)
        assertEquals(1L, note.previewRevision)
    }

    @Test
    fun emptyPublicationClearsVisiblePreviewOnlyOnce() = runBlocking {
        noteDao.publishPreview(noteId, NotePreviewGenerationResult.Generated("existing.png"))

        noteDao.publishPreview(noteId, NotePreviewGenerationResult.Empty)
        noteDao.publishPreview(noteId, NotePreviewGenerationResult.Empty)

        val note = requireNotNull(noteDao.getNoteById(noteId))
        assertEquals(null, note.previewPath)
        assertEquals(2L, note.previewRevision)
    }
}
