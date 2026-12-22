// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.viewport

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.model.CanvasConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasMetricsPersistenceTest {
    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val notes = database.noteDao()

    @After
    fun close() = database.close()

    /** The sidebar renames the open note, whose canvas saves its size at any time. */
    @Test
    fun savingTheCanvasSizeKeepsARenameThatCameInBetween() = runBlocking {
        val id = notes.insertNote(NoteEntity(title = "Old name", folderId = null))
        val renamedAfterTheRead = object : NoteDao by notes {
            override suspend fun getNoteById(noteId: Long): NoteEntity? = notes.getNoteById(noteId).also { read ->
                notes.updateNote(requireNotNull(read).copy(title = "New name"))
            }
        }

        controller(id, renamedAfterTheRead).persistCanvasMetrics()

        val saved = requireNotNull(notes.getNoteById(id))
        assertEquals("New name", saved.title)
        assertEquals(listOf(1_000f, 2_000f, 2_000f), listOf(saved.canvasWidth, saved.canvasHeight, saved.canvasPageHeight))
    }

    private fun controller(noteId: Long, noteDao: NoteDao) = CanvasViewportController(
        noteId = noteId,
        state = CanvasUiState(initialSavedCanvasPageHeight = 2_000f).apply {
            savedCanvasWidth = 1_000f
            savedCanvasHeight = 2_000f
        },
        scope = CoroutineScope(Dispatchers.Unconfined),
        viewportScroller = object : ViewportFlingScroller {
            override val currentX = 0
            override val currentY = 0
            override fun fling(startX: Int, startY: Int, velocityX: Int, velocityY: Int, minX: Int, maxX: Int, minY: Int, maxY: Int) = Unit
            override fun computeScrollOffset() = false
            override fun forceFinished(finished: Boolean) = Unit
        },
        defaultCanvasConfigProvider = { CanvasConfig() },
        canvasPageGapPxProvider = { 0f },
        pageContentsProvider = { emptyList() },
        imageObjectsProvider = { emptyList() },
        mathWidgetsProvider = { emptyList() },
        layoutRevisionProvider = { 0 },
        strokePageCountProvider = { 1 },
        noteDao = noteDao,
        persistChanges = { _, write ->
            runBlocking { write() }
            Job().apply { complete() }
        },
        historyCanvasViewProvider = { null },
        historyRedrawScheduler = object : HistoryRedrawScheduler {
            override fun requestRedraw(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
            override fun requestRedrawAfterInputIdle(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
            override fun flushNow(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
            override fun onRealtimeInputStarted() = Unit
            override fun onRealtimeInputEnded() = Unit
        },
        onViewportFlingFinished = {},
    )
}
