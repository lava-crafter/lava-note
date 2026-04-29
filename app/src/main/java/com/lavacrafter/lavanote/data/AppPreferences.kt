package com.lavacrafter.notes.data

import android.content.Context
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.canvasConfigFromPreference
import com.lavacrafter.notes.model.toPreferenceValue
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig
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
        val TOOLBAR_CONFIG = stringPreferencesKey("toolbar_config")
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

    val toolbarConfig: Flow<ToolbarLayoutConfig> = context.dataStore.data
        .map { preferences ->
            decodeToolbarConfig(preferences[TOOLBAR_CONFIG])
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

    suspend fun setToolbarConfig(config: ToolbarLayoutConfig) {
        context.dataStore.edit { preferences ->
            preferences[TOOLBAR_CONFIG] = encodeToolbarConfig(config)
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

    @OptIn(ExperimentalSerializationApi::class)
    private fun encodeToolbarConfig(config: ToolbarLayoutConfig): String {
        val bytes = ProtoBuf.encodeToByteArray(ToolbarLayoutConfig.serializer(), config.sanitized())
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun decodeToolbarConfig(encoded: String?): ToolbarLayoutConfig {
        if (encoded.isNullOrBlank()) {
            return ToolbarLayoutConfig()
        }
        return runCatching {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            ProtoBuf.decodeFromByteArray(ToolbarLayoutConfig.serializer(), bytes)
        }.getOrDefault(ToolbarLayoutConfig()).sanitized()
    }
}
