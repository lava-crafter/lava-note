package com.lavacrafter.notes.library

import com.lavacrafter.notes.data.HomeLanding
import org.junit.Assert.assertEquals
import org.junit.Test

class LibrarySelectionTest {
    @Test
    fun homeLandingMapsOnlyToSupportedInitialSelections() {
        assertEquals(HOME_FOLDER_ID, HomeLanding.HOME_FOLDER.toLibrarySelectionId())
        assertEquals(null, HomeLanding.ALL_NOTES.toLibrarySelectionId())
        assertEquals(RECENT_FOLDER_ID, HomeLanding.RECENT_NOTES.toLibrarySelectionId())
    }
}
