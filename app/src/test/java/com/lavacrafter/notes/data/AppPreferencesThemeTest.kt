// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppPreferencesThemeTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun earlierDarkModeSwitchKeepsItsChoiceAndUntouchedFollowsSystem() = runBlocking {
        assertEquals(ThemeMode.SYSTEM, preferencesWith().themeMode.first())
        assertEquals(ThemeMode.DARK, preferencesWith { it[LEGACY_DARK_MODE] = true }.themeMode.first())
        assertEquals(ThemeMode.LIGHT, preferencesWith { it[LEGACY_DARK_MODE] = false }.themeMode.first())
    }

    @Test
    fun earlierAccentBecomesBlueAndUntouchedBecomesOrange() = runBlocking {
        assertEquals(ColorFamily.ORANGE, preferencesWith().colorFamily.first())
        listOf("#1976D2", "#42A5F5", "#3F51B5", "#0097A7", "#0D47A1", "not a color").forEach { accent ->
            assertEquals(accent, ColorFamily.BLUE, preferencesWith { it[LEGACY_ACCENT] = accent }.colorFamily.first())
        }
    }

    @Test
    fun newChoicesWinOverEarlierSettingsWhichStayForOlderVersions() = runBlocking {
        val store = store()
        store.edit {
            it[LEGACY_DARK_MODE] = true
            it[LEGACY_ACCENT] = "#1976D2"
        }
        val preferences = AppPreferences(RuntimeEnvironment.getApplication(), store)

        preferences.setThemeMode(ThemeMode.SYSTEM)
        preferences.setColorFamily(ColorFamily.GREEN)

        assertEquals(ThemeMode.SYSTEM, preferences.themeMode.first())
        assertEquals(ColorFamily.GREEN, preferences.colorFamily.first())
        val stored = store.data.first()
        assertEquals(true, stored[LEGACY_DARK_MODE])
        assertEquals("#1976D2", stored[LEGACY_ACCENT])
    }

    @Test
    fun unknownStoredValuesFallBackLikeMissingOnes() {
        assertEquals(ThemeMode.DARK, resolveThemeMode("SEPIA", legacyDarkMode = true))
        assertEquals(ThemeMode.SYSTEM, resolveThemeMode("SEPIA", legacyDarkMode = null))
        assertEquals(ColorFamily.ORANGE, resolveColorFamily("TEAL", legacyAccentColor = null))
    }

    private suspend fun preferencesWith(setUp: (androidx.datastore.preferences.core.MutablePreferences) -> Unit = {}): AppPreferences {
        val store = store()
        store.edit(setUp)
        return AppPreferences(RuntimeEnvironment.getApplication(), store)
    }

    private fun store(): DataStore<Preferences> {
        val file = File(RuntimeEnvironment.getApplication().cacheDir, "theme-preferences-${UUID.randomUUID()}.preferences_pb")
        return PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
    }

    private companion object {
        val LEGACY_DARK_MODE = booleanPreferencesKey("is_dark_mode")
        val LEGACY_ACCENT = stringPreferencesKey("accent_color")
    }
}
