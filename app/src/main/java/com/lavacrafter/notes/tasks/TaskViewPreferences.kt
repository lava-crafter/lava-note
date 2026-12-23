// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import android.content.Context
import androidx.datastore.preferences.preferencesDataStore
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

interface TaskViewPreferenceStore {
    val values: Flow<TaskViewPreferences>
    suspend fun selectBoard(boardId: String)
    suspend fun setView(boardId: String, value: TaskViewPreference)
}
private val Context.taskViewDataStore by preferencesDataStore("task_views")
class DataStoreTaskViewPreferences(context: Context) : TaskViewPreferenceStore {
    private val store = context.applicationContext.taskViewDataStore
    private val key = stringPreferencesKey("views_v1")
    private val json = Json { encodeDefaults = true }
    override val values = store.data.map { prefs -> prefs[key]?.let { json.decodeFromString<TaskViewPreferences>(it) } ?: TaskViewPreferences() }
    override suspend fun selectBoard(boardId: String) { update { it.copy(selectedBoardId = boardId) } }
    override suspend fun setView(boardId: String, value: TaskViewPreference) { update { it.copy(boards = it.boards + (boardId to value)) } }
    /** Sync can give the board of all tasks another ID ([from] becomes [to]); how it is shown here stays. */
    suspend fun replaceBoard(from: String, to: String) {
        update { old ->
            val view = old.boards[from]
            old.copy(
                selectedBoardId = if (old.selectedBoardId == from) to else old.selectedBoardId,
                boards = if (view == null) old.boards else old.boards - from + (to to view),
            )
        }
    }
    private suspend fun update(block: (TaskViewPreferences) -> TaskViewPreferences) {
        store.edit { prefs ->
            val before = prefs[key]?.let { json.decodeFromString<TaskViewPreferences>(it) } ?: TaskViewPreferences()
            prefs[key] = json.encodeToString(block(before))
        }
    }
}
