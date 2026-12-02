// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuickColorSettingsTest {
    @Test
    fun defaultsContainFiveIndependentColorsForEachFamily() {
        val settings = QuickColorSettingsSnapshot()

        assertEquals(QuickColorSettingsSnapshot.ColorCount, settings.penColors.size)
        assertEquals(QuickColorSettingsSnapshot.ColorCount, settings.highlighterColors.size)
        assertEquals(0xFF1F1F1F.toInt(), settings.penColors.first())
        assertEquals(0xFFFFF176.toInt(), settings.highlighterColors.first())
    }

    @Test
    fun sanitizePadsShortListsTruncatesLongListsAndMakesColorsOpaque() {
        val settings = QuickColorSettingsSnapshot(
            penColors = listOf(0x00112233, 0x80445566.toInt()),
            highlighterColors = (0..7).toList(),
        ).sanitized()

        assertEquals(
            listOf(0xFF112233.toInt(), 0xFF445566.toInt()) + QuickColorSettingsSnapshot.DefaultPenColors.drop(2),
            settings.penColors,
        )
        assertEquals(listOf(0xFF000000.toInt(), 0xFF000001.toInt(), 0xFF000002.toInt(), 0xFF000003.toInt(), 0xFF000004.toInt()), settings.highlighterColors)
    }

    @Test
    fun sanitizeClearsInvalidIndexes() {
        val settings = QuickColorSettingsSnapshot(lastPenIndex = -1, lastHighlighterIndex = 5).sanitized()

        assertNull(settings.lastPenIndex)
        assertNull(settings.lastHighlighterIndex)
    }

    @Test
    fun penAndHighlighterUpdatesRemainIndependent() {
        val state = com.lavacrafter.notes.canvas.tools.QuickColorSettingsState()

        state.updateColor(QuickColorFamily.PEN, 1, 0x00112233)
        state.updateColor(QuickColorFamily.HIGHLIGHTER, 2, 0x00445566)

        assertEquals(0xFF112233.toInt(), state.snapshot.penColors[1])
        assertEquals(0xFF445566.toInt(), state.snapshot.highlighterColors[2])
        assertEquals(1, state.snapshot.lastPenIndex)
        assertEquals(2, state.snapshot.lastHighlighterIndex)
    }

    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun serializationRoundTripPreservesSanitizedSettings() {
        val settings = QuickColorSettingsSnapshot(
            penColors = listOf(0x00112233),
            lastPenIndex = 0,
        ).sanitized()

        val encoded = ProtoBuf.encodeToByteArray(QuickColorSettingsSnapshot.serializer(), settings)
        val restored = ProtoBuf.decodeFromByteArray(QuickColorSettingsSnapshot.serializer(), encoded).sanitized()

        assertEquals(settings, restored)
    }
}
