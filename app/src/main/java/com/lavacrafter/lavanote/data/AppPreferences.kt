package com.lavacrafter.lavanote.data

import android.content.Context
import android.util.Base64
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
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

class AppPreferences(private val context: Context) {

    companion object {
        val IS_STYLUS_ONLY = booleanPreferencesKey("is_stylus_only")
        val IS_DARK_MODE = booleanPreferencesKey("is_dark_mode")
        val GRID_TYPE = stringPreferencesKey("grid_type")
        val DEFAULT_CANVAS_CONFIG = stringPreferencesKey("default_canvas_config")
        val BRUSH_SETTINGS = stringPreferencesKey("brush_settings")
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

    val brushSettings: Flow<BrushSettingsSnapshot> = context.dataStore.data
        .map { preferences ->
            decodeBrushSettings(preferences[BRUSH_SETTINGS])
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

    suspend fun setBrushSettings(settings: BrushSettingsSnapshot) {
        context.dataStore.edit { preferences ->
            preferences[BRUSH_SETTINGS] = encodeBrushSettings(settings)
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun encodeBrushSettings(settings: BrushSettingsSnapshot): String {
        val bytes = ProtoBuf.encodeToByteArray(BrushSettingsSnapshot.serializer(), settings)
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun decodeBrushSettings(encoded: String?): BrushSettingsSnapshot {
        if (encoded.isNullOrBlank()) {
            return BrushSettingsSnapshot()
        }
        return runCatching {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            ProtoBuf.decodeFromByteArray(BrushSettingsSnapshot.serializer(), bytes)
        }.getOrDefault(BrushSettingsSnapshot())
    }
}
