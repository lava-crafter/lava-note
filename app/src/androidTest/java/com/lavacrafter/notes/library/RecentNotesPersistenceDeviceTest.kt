// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import android.content.Context
import android.content.ContextWrapper
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.workspace.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.datastore.preferences.core.PreferenceDataStoreFactory

private fun isolatedPreferencesContext(): Context {
    val base = InstrumentationRegistry.getInstrumentation().targetContext
    return object : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = File(base.filesDir, "phase2-test-preferences").apply { mkdirs() }
    }
}

private suspend fun withTestPreferences(block: suspend (Context, AppPreferences) -> Unit) {
    val context = isolatedPreferencesContext()
    val job = SupervisorJob()
    val dataStore = PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) {
        context.preferencesDataStoreFile("phase2-history")
    }
    try { block(context, AppPreferences(context, dataStore)) }
    finally { job.cancelAndJoin() }
}

class RecentNotesPersistenceDeviceTest {
    @Test fun openingAndActivatingWorkspaceTabsUpdatesRecentOrder() = runBlocking {
        withTestPreferences { context, preferences ->
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val store = ViewModelStore()
        try {
            (601L..603L).forEach { database.noteDao().insertNote(NoteEntity(it, "Note $it", null)) }
            val repository = WorkspaceRepository(database.workspaceDao())
            val model = withContext(Dispatchers.Main) {
                val factory = object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T = WorkspaceViewModel(
                        database.noteDao(), preferences, repository,
                        MathPageStateStore(NoteContentRepository(context, StrokeManager()), repository)) as T
                }
                ViewModelProvider(store, factory)[WorkspaceViewModel::class.java]
            }
            suspend fun waitRecent(id: Long) = withTimeout(10000) { preferences.recentOpenedNoteIds.first { it.firstOrNull() == id } }
            withContext(Dispatchers.Main) { model.openStandaloneNote(601) }
            waitRecent(601)
            withContext(Dispatchers.Main) { model.openNote(602) }
            waitRecent(602)
            val state = model.state.value
            val first = state.tabs.values.first { it.noteId == 601L }
            withContext(Dispatchers.Main) { model.activate(WorkspaceTabRef(state.workspaceId, state.focusedPaneId, first.tabId, first.noteId)) }
            assertEquals(listOf(601L, 602L), waitRecent(601).take(2))
            withContext(Dispatchers.Main) { model.openNote(999999) }
            assertFalse(preferences.recentOpenedNoteIds.first().contains(999999))
            withContext(Dispatchers.Main) { model.openNote(602); model.openNote(603) }
            assertEquals(listOf(603L, 602L, 601L), waitRecent(603).take(3))
        } finally {
            withContext(Dispatchers.Main) { store.clear() }
            database.close()
        }
        }
    }
}

/** Run the two methods in separate instrumentation processes to verify disk recovery. */
class RecentNotesProcessRecoveryDeviceTest {
    @Test fun prepareHistory() = runBlocking {
        withTestPreferences { _, preferences ->
        (101L..225L).forEach { preferences.recordNoteOpened(it) }
        preferences.recordNoteOpened(110)
        preferences.recordNoteOpened(105)
        assertEquals(listOf(105L, 110L, 225L, 224L, 223L), preferences.recentOpenedNoteIds.first().take(5))
        assertEquals(RECENT_OPENED_HISTORY_LIMIT, preferences.recentOpenedNoteIds.first().size)
        }
    }
    @Test fun recoverHistory() = runBlocking {
        withTestPreferences { _, preferences ->
        val ids = preferences.recentOpenedNoteIds.first()
        assertEquals(listOf(105L, 110L, 225L, 224L, 223L), ids.take(5))
        assertEquals(RECENT_OPENED_HISTORY_LIMIT, ids.size)
        val model = NoteBrowserModel(emptyList(), listOf(BrowserNote("110", "Still exists", null), BrowserNote("224", "Another", null)))
        assertEquals(listOf("110", "224"), model.recent(ids).map { it.id })
        }
    }
}
