package com.lavacrafter.notes.data

import android.content.Context
import android.content.ContextWrapper
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
    fun locationKeysRoundTripAndRejectInvalidValues() {
        assertEquals(LibraryLocationKey.All, LibraryLocationKey.fromStorageKey("all"))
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
    }

    @Test
    fun unknownStoredValuesUseSafeDefaults() {
        assertEquals(UiShapeProfile.EXPRESSIVE, UiShapeProfile.fromStored("unknown"))
        assertEquals(ToolbarDockPolicy.DISABLED, ToolbarDockPolicy.fromStored("unknown"))
        assertEquals(LibraryContentMode.GRID, LibraryContentMode.fromStored("unknown"))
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
