// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace

import androidx.room.Room
import com.lavacrafter.notes.data.AppDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MathNavigationPersistenceTest {
    @Test
    fun mathSessionSurvivesDatabaseReopenAndCanvasSaves() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val databaseName = "math-navigation.db"
        val database = Room.databaseBuilder(context, AppDatabase::class.java, databaseName)
            .allowMainThreadQueries().build()
        try {
            val repository = WorkspaceRepository(database.workspaceDao())
            val first = MathPageViewportSnapshot(1, 64f, 2.0, 3.0, 800f, 600f)
            val second = first.copy(pageId = 2, scale = 128f, centerX = -12.5)
            repository.saveMathNavigation(99, MathNavigationSnapshot(1, mapOf(1L to first)))
            repository.saveMathNavigation(99, MathNavigationSnapshot(2, mapOf(2L to second)))
            val canvas = CanvasViewportSnapshot(2f, 125.0, 250.0)
            repository.saveNoteLastSession(99, PaneDocumentViewState(canvasViewport = canvas))
            val reopened = WorkspaceRepository(database.workspaceDao()).loadNoteLastSession(99)!!
            assertEquals(canvas, reopened.canvasViewport)
            assertEquals(MathNavigationSnapshot(2, mapOf(1L to first, 2L to second)), reopened.mathNavigation)
            repository.saveMathNavigation(99, MathNavigationSnapshot(1, mapOf(1L to first.copy(centerY = -7.0))))
            repository.saveMathNavigation(99, MathNavigationSnapshot(viewports = mapOf(2L to second)))
            assertEquals(1L, repository.loadNoteLastSession(99)!!.mathNavigation.lastPageId)
            assertEquals(canvas, repository.loadNoteLastSession(99)!!.canvasViewport)
            assertEquals(second, repository.loadNoteLastSession(99)!!.mathNavigation.viewports[2])
            database.close()
            val reopenedDatabase = Room.databaseBuilder(context, AppDatabase::class.java, databaseName)
                .allowMainThreadQueries().build()
            try {
                val persisted = WorkspaceRepository(reopenedDatabase.workspaceDao()).loadNoteLastSession(99)!!
                assertEquals(canvas, persisted.canvasViewport)
                assertEquals(MathNavigationSnapshot(1, mapOf(1L to first.copy(centerY = -7.0), 2L to second)), persisted.mathNavigation)
            } finally { reopenedDatabase.close() }
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }
}
