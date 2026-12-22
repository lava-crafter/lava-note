// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import android.content.ContextWrapper
import android.util.Base64
import java.io.File
import java.util.UUID
import com.lavacrafter.notes.canvas.tools.CanvasBrushState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppPreferencesExpressiveUiTest {
    @Test
    fun newPreferencesUsePhaseOneDefaults() = runBlocking {
        val preferences = AppPreferences(isolatedContext())
        val freshLocation = LibraryLocationKey.Folder(Long.MAX_VALUE)

        assertEquals(UiShapeProfile.EXPRESSIVE, preferences.uiShapeProfile.first())
        assertEquals(ToolbarDockPolicy.DISABLED, preferences.toolbarDockPolicy.first())
        assertEquals(HomeLanding.HOME_FOLDER, preferences.homeLanding.first())
        assertEquals(LibraryContentMode.GRID, preferences.libraryContentMode(freshLocation).first())
    }

    @Test
    fun shapeAndDockPoliciesPersistAcrossInstances() = runBlocking {
        val context = isolatedContext()
        val preferences = AppPreferences(context)

        preferences.setUiShapeProfile(UiShapeProfile.SQUARE)
        preferences.setToolbarDockPolicy(ToolbarDockPolicy.AUTO_EDGE)

        val reloaded = AppPreferences(context)
        assertEquals(UiShapeProfile.SQUARE, reloaded.uiShapeProfile.first())
        assertEquals(ToolbarDockPolicy.AUTO_EDGE, reloaded.toolbarDockPolicy.first())
    }

    @Test
    fun homeLandingPersistsAcrossInstances() = runBlocking {
        val context = isolatedContext()
        val preferences = AppPreferences(context)

        HomeLanding.entries.forEach { landing ->
            preferences.setHomeLanding(landing)
            assertEquals(landing, AppPreferences(context).homeLanding.first())
        }
        preferences.setHomeLanding(HomeLanding.HOME_FOLDER)
    }

    @Test
    fun allNotesIsHiddenUntilTurnedOn() = runBlocking {
        val context = isolatedContext()
        val preferences = AppPreferences(context)

        assertEquals(false, preferences.showAllNotes.first())
        preferences.setShowAllNotes(true)
        assertEquals(true, AppPreferences(context).showAllNotes.first())
    }

    @Test
    fun locationKeysRoundTripAndRejectInvalidValues() {
        assertEquals(LibraryLocationKey.All, LibraryLocationKey.fromStorageKey("all"))
        assertEquals(LibraryLocationKey.Home, LibraryLocationKey.fromStorageKey("home"))
        assertEquals(LibraryLocationKey.Recent, LibraryLocationKey.fromStorageKey("recent"))
        assertEquals(LibraryLocationKey.Trash, LibraryLocationKey.fromStorageKey("trash"))
        assertEquals(LibraryLocationKey.Folder(42), LibraryLocationKey.fromStorageKey("folder:42"))
        assertNull(LibraryLocationKey.fromStorageKey("folder:not-a-number"))
        assertNull(LibraryLocationKey.fromStorageKey("folder:-1"))
        assertNull(LibraryLocationKey.fromStorageKey("unknown"))
    }

    @Test
    fun libraryContentModeIsScopedToLocationAndFallsBackToGrid() = runBlocking {
        val context = isolatedContext()
        val preferences = AppPreferences(context)
        val firstFolder = LibraryLocationKey.Folder(700_001)
        val secondFolder = LibraryLocationKey.Folder(700_002)

        preferences.setLibraryContentMode(firstFolder, LibraryContentMode.DETAILS)

        assertEquals(LibraryContentMode.DETAILS, AppPreferences(context).libraryContentMode(firstFolder).first())
        assertEquals(LibraryContentMode.GRID, AppPreferences(context).libraryContentMode(secondFolder).first())

        preferences.setLibraryContentMode(LibraryLocationKey.Home, LibraryContentMode.DETAILS)

        assertEquals(LibraryContentMode.DETAILS, AppPreferences(context).libraryContentMode(LibraryLocationKey.Home).first())
        assertEquals(LibraryContentMode.GRID, AppPreferences(context).libraryContentMode(LibraryLocationKey.All).first())
    }

    @Test
    fun unknownStoredValuesUseSafeDefaults() {
        assertEquals(UiShapeProfile.EXPRESSIVE, UiShapeProfile.fromStored("unknown"))
        assertEquals(ToolbarDockPolicy.DISABLED, ToolbarDockPolicy.fromStored("unknown"))
        assertEquals(HomeLanding.HOME_FOLDER, HomeLanding.fromStored(null))
        assertEquals(HomeLanding.HOME_FOLDER, HomeLanding.fromStored("unknown"))
        assertEquals(LibraryContentMode.GRID, LibraryContentMode.fromStored("unknown"))
    }

    @Test
    fun brushSettingsV2PersistAcrossInstances() = runBlocking {
        val context = isolatedContext()
        val state = CanvasBrushState()
        val added = state.addPenPreset()
        added.size = 11f

        AppPreferences(context).setBrushSettings(state.snapshot())
        val restored = CanvasBrushState().apply {
            restore(AppPreferences(context).brushSettings.first())
        }

        assertEquals(4, restored.penPresets.size)
        assertEquals(added.id, restored.selectedPenPresetId)
        assertEquals(11f, restored.selectedPenPreset().size, 0f)
    }

    @Test
    fun deletedPenPresetStaysDeletedAfterReload() = runBlocking {
        val context = isolatedContext()
        val state = CanvasBrushState()
        val added = state.addPenPreset()
        state.deletePenPreset(added.id)

        AppPreferences(context).setBrushSettings(state.snapshot())
        val restored = CanvasBrushState().apply {
            restore(AppPreferences(context).brushSettings.first())
        }

        assertEquals(3, restored.penPresets.size)
        assertEquals(state.selectedPenPresetId, restored.selectedPenPresetId)
    }

    @Test
    fun penOrderAndDeletedDefaultPenPersistAcrossInstances() = runBlocking {
        val context = isolatedContext()
        val state = CanvasBrushState()
        state.movePenPreset(com.lavacrafter.notes.canvas.tools.BrushPresetId.DefaultPencil, 0)
        state.deletePenPreset(com.lavacrafter.notes.canvas.tools.BrushPresetId.DefaultPen2)
        AppPreferences(context).setBrushSettings(state.snapshot())
        val restored = CanvasBrushState().apply { restore(AppPreferences(context).brushSettings.first()) }
        assertEquals(state.snapshot(), restored.snapshot())
        assertEquals(listOf("pencil", "fountain-pen-1"), restored.penPresets.map { it.id.value })
    }

    @Test
    fun legacyBrushSettingsDecodeIntoV2MigrationData() {
        val encoded = encodeLegacyBrushSettings(
            LegacyBrushSettingsSnapshot(
                selectedPenPresetId = "PEN_2",
                pen2 = LegacyBrushPresetSnapshot(colorArgb = android.graphics.Color.BLUE, size = 8f, alpha = 0.25f),
            ),
        )

        val restored = CanvasBrushState().apply {
            restore(AppPreferences(isolatedContext()).decodeBrushSettings(encoded))
        }

        assertEquals(android.graphics.Color.BLUE, restored.selectedPenPreset().snapshot().colorArgb)
        assertEquals(8f, restored.selectedPenPreset().size, 0f)
    }

    @Test
    fun malformedBrushSettingsFallBackToDefaults() {
        val decoded = AppPreferences(isolatedContext()).decodeBrushSettings("not-base64")

        assertEquals(2, decoded.version)
        assertEquals(emptyList<BrushPresetSnapshot>(), decoded.penPresets)
    }

    @Test
    fun quickColorsPersistAcrossInstancesAndMalformedDataUsesDefaults() = runBlocking {
        val context = isolatedContext()
        val settings = QuickColorSettingsSnapshot(
            penColors = listOf(0x00112233),
            lastPenIndex = 0,
            lastHighlighterIndex = 9,
        )

        AppPreferences(context).setQuickColorSettings(settings)
        val restored = AppPreferences(context).quickColorSettings.first()

        assertEquals(0xFF112233.toInt(), restored.penColors.first())
        assertEquals(0, restored.lastPenIndex)
        assertNull(restored.lastHighlighterIndex)
        assertEquals(QuickColorSettingsSnapshot(), AppPreferences(context).decodeQuickColorSettings("not-base64"))
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun encodeLegacyBrushSettings(settings: LegacyBrushSettingsSnapshot): String {
        val bytes = ProtoBuf.encodeToByteArray(LegacyBrushSettingsSnapshot.serializer(), settings)
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private fun isolatedContext(): Context {
        val base = RuntimeEnvironment.getApplication()
        return object : ContextWrapper(base) {
            private val dataStoreFiles = File(
                base.cacheDir,
                "expressive-ui-preferences-${UUID.randomUUID()}",
            ).apply(File::mkdirs)

            override fun getApplicationContext(): Context = this

            override fun getFilesDir(): File = dataStoreFiles
        }
    }
}

@Serializable
private data class LegacyBrushPresetSnapshot(
    val colorArgb: Int = android.graphics.Color.BLACK,
    val size: Float = 5f,
    val alpha: Float = 1f,
)

@Serializable
private data class LegacyBrushSettingsSnapshot(
    val version: Int = 1,
    val selectedPenPresetId: String = "PEN_1",
    val selectedHighlighterPresetId: String = "HIGHLIGHTER_1",
    val pen1: LegacyBrushPresetSnapshot = LegacyBrushPresetSnapshot(),
    val pen2: LegacyBrushPresetSnapshot = LegacyBrushPresetSnapshot(colorArgb = 0xFF1565C0.toInt(), size = 5.5f),
    val pencil: LegacyBrushPresetSnapshot = LegacyBrushPresetSnapshot(colorArgb = 0xFF616161.toInt(), size = 4.5f, alpha = 0.72f),
    val highlighter1: LegacyBrushPresetSnapshot = LegacyBrushPresetSnapshot(colorArgb = 0xFFF9A825.toInt(), size = 30f, alpha = 0.4f),
    val highlighter2: LegacyBrushPresetSnapshot = LegacyBrushPresetSnapshot(colorArgb = 0xFF80CBC4.toInt(), size = 30f, alpha = 0.4f),
)
