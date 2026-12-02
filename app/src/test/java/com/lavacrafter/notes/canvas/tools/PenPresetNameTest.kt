// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.tools

import com.lavacrafter.notes.data.AdvancedPressureSettings
import com.lavacrafter.notes.data.BrushKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PenPresetNameTest {
    @Test
    fun namesAcceptOneThroughTenCharactersAndRejectBlankOrEleven() {
        val pen = CanvasBrushState().selectedPenPreset()
        assertTrue(pen.rename("笔"))
        assertEquals("笔", pen.name)
        assertTrue(pen.rename("一二三四五六七八九十"))
        assertFalse(pen.rename("一二三四五六七八九十一"))
        assertFalse(pen.rename(""))
        assertFalse(pen.rename("   "))
        assertEquals("一二三四五六七八九十", pen.name)
        assertTrue(pen.rename("  速记  "))
        assertEquals("速记", pen.name)
    }

    @Test
    fun supplementaryUnicodeCharactersCountAsOneCharacter() {
        val pen = CanvasBrushState().selectedPenPreset()
        assertTrue(pen.rename("🖊".repeat(10)))
        assertFalse(pen.rename("🖊".repeat(11)))
        assertEquals("🖊".repeat(10), pen.name)
    }

    @Test
    fun namesFollowTheirPenThroughReorderingAndRestoring() {
        val state = CanvasBrushState()
        val first = state.penPresets.first()
        val before = first.snapshot()
        assertTrue(first.rename("书写"))
        state.penPresets[1].rename("批注")
        state.movePenPreset(first.id, 2)
        val restored = CanvasBrushState().apply { restore(state.snapshot()) }
        assertEquals("书写", restored.penPresets.last().name)
        assertEquals("批注", restored.penPresets.first().name)
        assertEquals(before.copy(name = "书写"), restored.penPresets.last().snapshot())
        assertNull(restored.penPresets[1].name)
    }

    @Test
    fun legacyAutomaticNamesUseLocalizedLabelsButExplicitNamesSurvive() {
        val state = CanvasBrushState()
        val old = state.snapshot().copy(version = 3, penPresets = state.snapshot().penPresets.map {
            it.copy(name = when (it.kind) {
                BrushKind.FOUNTAIN_PEN -> "Fountain Pen 1"
                BrushKind.BALLPOINT_PEN -> "Ballpoint Pen"
                else -> "Pencil"
            })
        })
        state.restore(old)
        assertTrue(state.penPresets.all { it.name == null })
        state.penPresets.last().rename("Pencil")
        val restored = CanvasBrushState().apply { restore(state.snapshot()) }
        assertEquals("Pencil", restored.penPresets.last().name)
    }

    @Test
    fun eachDeletedPenKindCanBeCreatedWithItsOwnDefaults() {
        for (kind in listOf(BrushKind.FOUNTAIN_PEN, BrushKind.BALLPOINT_PEN, BrushKind.PENCIL)) {
            val state = CanvasBrushState()
            val original = state.penPresets.first { it.kind == kind }.snapshot()
            state.deletePenPreset(BrushPresetId(original.id))
            val restored = CanvasBrushState().apply { restore(state.snapshot()) }
            val added = restored.addPenPreset(kind)
            assertEquals(original.copy(id = added.id.value), added.snapshot())
        }
    }

    @Test
    fun explicitKindClonesLastEditedParametersOnlyWhenItsKindMatches() {
        val state = CanvasBrushState()
        val pencil = state.penPresets.last()
        pencil.pressureSettings = AdvancedPressureSettings(0.2f, 0.8f, 2f, 10f)
        pencil.size = 8f
        pencil.rename("草稿")
        state.markPenEdited(pencil.id)
        val clone = state.addPenPreset(BrushKind.PENCIL)
        assertEquals(pencil.snapshot().copy(id = clone.id.value, name = null), clone.snapshot())
        val ballpoint = state.addPenPreset(BrushKind.BALLPOINT_PEN)
        assertEquals(state.penPresets[1].snapshot().copy(id = ballpoint.id.value), ballpoint.snapshot())
    }
}
