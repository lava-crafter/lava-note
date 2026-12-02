// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import org.junit.Assert.assertEquals
import org.junit.Test

class PaperStyleMigrationTest {
    @Test
    fun legacyPreferenceValuesMapToTypedStyles() {
        assertEquals(PaperStyle.Blank, PaperStyle.fromStored("Blank"))
        assertEquals(PaperStyle.Lined, PaperStyle.fromStored("Line"))
        assertEquals(PaperStyle.Grid, PaperStyle.fromStored("Graph"))
        assertEquals(PaperStyle.Blank, PaperStyle.fromStored("unknown"))
        assertEquals(PaperStyle.Blank, PaperStyle.fromStored(null))
    }

    @Test
    fun legacyCornellContentAndDefaultsNormalizeToBlank() {
        val background = PageBackgroundData(kind = PageBackgroundKind.CORNELL, params = mapOf("spacing" to "20"))
        assertEquals(PageBackgroundKind.BLANK, background.withLegacyCornellAsBlank().kind)
        assertEquals(
            PageBackgroundKind.BLANK,
            NotePageDefaults(defaultBackground = background).withLegacyCornellAsBlank().defaultBackground.kind,
        )
        assertEquals(
            PageBackgroundKind.BLANK,
            PageContentData(background = background).withLegacyCornellAsBlank().background.kind,
        )
    }
}
