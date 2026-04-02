/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/
package com.lavacrafter.lavanote.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.lavacrafter.lavanote.model.CanvasConfig
import com.lavacrafter.lavanote.model.canvasConfigFromPreference
import com.lavacrafter.lavanote.model.toPreferenceValue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

class AppPreferences(private val context: Context) {

    companion object {
        val IS_STYLUS_ONLY = booleanPreferencesKey("is_stylus_only")
        val IS_DARK_MODE = booleanPreferencesKey("is_dark_mode")
        val GRID_TYPE = stringPreferencesKey("grid_type")
        val DEFAULT_CANVAS_CONFIG = stringPreferencesKey("default_canvas_config")
    }

    val isStylusOnly: Flow<Boolean> = context.dataStore.data
        .map { preferences ->
            preferences[IS_STYLUS_ONLY] ?: true
        }

    val isDarkMode: Flow<Boolean> = context.dataStore.data
        .map { preferences ->
            preferences[IS_DARK_MODE] ?: false
        }

    val gridType: Flow<String> = context.dataStore.data
        .map { preferences ->
            preferences[GRID_TYPE] ?: "Graph"
        }

    val defaultCanvasConfig: Flow<CanvasConfig> = context.dataStore.data
        .map { preferences ->
            canvasConfigFromPreference(preferences[DEFAULT_CANVAS_CONFIG])
        }

    suspend fun setStylusOnly(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[IS_STYLUS_ONLY] = enabled
        }
    }

    suspend fun setDarkMode(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[IS_DARK_MODE] = enabled
        }
    }

    suspend fun setGridType(type: String) {
        context.dataStore.edit { preferences ->
            preferences[GRID_TYPE] = type
        }
    }

    suspend fun setDefaultCanvasConfig(config: CanvasConfig) {
        context.dataStore.edit { preferences ->
            preferences[DEFAULT_CANVAS_CONFIG] = config.toPreferenceValue()
        }
    }
}
