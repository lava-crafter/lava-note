// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.toolbar

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalSerializationApi::class)
class ToolbarConfigSerializationTest {
    /** P7-B1: the note page has no math editor; saved layouts keep decoding to the same actions. */
    @Test
    fun retiredMathEditorIsDroppedAndLaterActionsKeepTheirMeaning() {
        // ProtoBuf stores enum ordinals: the order of actions must never change.
        assertEquals(listOf("PEN", "HIGHLIGHTER", "ERASER", "LASSO", "ADD_PAGE", "PDF_IMPORT", "MATH_PAGE", "MATH_EDITOR",
            "SHAPES", "UNDO", "REDO", "TWO_FINGER_SCROLL"), ToolbarAction.entries.map { it.name })
        val saved = ToolbarLayoutConfig(visibleActions = listOf(ToolbarAction.PEN, ToolbarAction.MATH_EDITOR, ToolbarAction.SHAPES,
            ToolbarAction.UNDO), schemaVersion = 1)
        val decoded = ProtoBuf.decodeFromByteArray(ToolbarLayoutConfig.serializer(),
            ProtoBuf.encodeToByteArray(ToolbarLayoutConfig.serializer(), saved)).sanitized()
        assertEquals(listOf(ToolbarAction.PEN, ToolbarAction.SHAPES, ToolbarAction.UNDO, ToolbarAction.ERASER), decoded.visibleActions)
        assertEquals(ToolbarLayoutConfig.CURRENT_SCHEMA_VERSION, decoded.schemaVersion)
        // A layout of only retired actions falls back to the essentials, never to the retired action.
        assertEquals(false, ToolbarAction.MATH_EDITOR in ToolbarLayoutConfig(visibleActions = listOf(ToolbarAction.MATH_EDITOR)).sanitized().visibleActions)
    }

    @Test
    fun legacyConfigDecodesAsFloatingAtLegacyPosition() {
        val legacy = LegacyToolbarLayoutConfig(
            orientation = ToolbarOrientation.VERTICAL,
            visibleActions = listOf(ToolbarAction.PEN, ToolbarAction.ERASER),
            position = ToolbarPosition(0.8f, 0.3f),
        )

        val decoded = ProtoBuf.decodeFromByteArray(
            ToolbarLayoutConfig.serializer(),
            ProtoBuf.encodeToByteArray(LegacyToolbarLayoutConfig.serializer(), legacy),
        )

        assertEquals(ToolbarOrientation.VERTICAL, decoded.orientation)
        assertEquals(ToolbarPosition(0.8f, 0.3f), decoded.position)
        assertEquals(ToolbarDockEdge.NONE, decoded.dockEdge)
        assertEquals(0.5f, decoded.dockedOffset)
        assertEquals(DEFAULT_TOOLBAR_SCALE, decoded.toolbarScale)
        assertEquals(DEFAULT_TOOLBAR_ICON_SCALE, decoded.iconScale)
    }

    @Test
    fun dockedConfigRoundTripsWithoutChangingFloatingState() {
        val config = ToolbarLayoutConfig(
            orientation = ToolbarOrientation.VERTICAL,
            position = ToolbarPosition(0.74f, 0.26f),
            dockEdge = ToolbarDockEdge.RIGHT,
            dockedOffset = 0.61f,
        )

        val decoded = ProtoBuf.decodeFromByteArray(
            ToolbarLayoutConfig.serializer(),
            ProtoBuf.encodeToByteArray(ToolbarLayoutConfig.serializer(), config),
        )

        assertEquals(config, decoded)
    }

    @Test
    fun preSizingConfigKeepsAllFieldsAndGetsSizingDefaults() {
        val legacy = PreSizingToolbarLayoutConfig(
            orientation = ToolbarOrientation.VERTICAL,
            visibleActions = listOf(ToolbarAction.PEN, ToolbarAction.ERASER),
            position = ToolbarPosition(0.2f, 0.8f),
            dockEdge = ToolbarDockEdge.LEFT,
            dockedOffset = 0.3f,
        )
        val decoded = ProtoBuf.decodeFromByteArray(
            ToolbarLayoutConfig.serializer(),
            ProtoBuf.encodeToByteArray(PreSizingToolbarLayoutConfig.serializer(), legacy),
        )

        assertEquals(legacy.orientation, decoded.orientation)
        assertEquals(legacy.visibleActions, decoded.visibleActions)
        assertEquals(legacy.position, decoded.position)
        assertEquals(legacy.dockEdge, decoded.dockEdge)
        assertEquals(legacy.dockedOffset, decoded.dockedOffset)
        assertEquals(DEFAULT_TOOLBAR_SCALE, decoded.toolbarScale)
        assertEquals(DEFAULT_TOOLBAR_ICON_SCALE, decoded.iconScale)
    }

    @Test
    fun sizingRoundTripsAndSanitizesInvalidValues() {
        val config = ToolbarLayoutConfig(toolbarScale = 1.15f, iconScale = 0.9f)
        val decoded = ProtoBuf.decodeFromByteArray(
            ToolbarLayoutConfig.serializer(),
            ProtoBuf.encodeToByteArray(ToolbarLayoutConfig.serializer(), config),
        )
        assertEquals(config, decoded)

        val sanitized = config.copy(
            toolbarScale = Float.NaN,
            iconScale = Float.POSITIVE_INFINITY,
        ).sanitized()
        assertEquals(DEFAULT_TOOLBAR_SCALE, sanitized.toolbarScale)
        assertEquals(DEFAULT_TOOLBAR_ICON_SCALE, sanitized.iconScale)
        val clamped = config.copy(toolbarScale = 9f, iconScale = -1f).sanitized()
        assertEquals(MAX_TOOLBAR_SCALE, clamped.toolbarScale)
        assertEquals(MIN_TOOLBAR_ICON_SCALE, clamped.iconScale)
        assertEquals(
            ToolbarLayoutConfig.CURRENT_SCHEMA_VERSION,
            ToolbarLayoutConfig().sanitized().schemaVersion,
        )
    }
}

@Serializable
private data class LegacyToolbarLayoutConfig(
    val orientation: ToolbarOrientation = ToolbarOrientation.HORIZONTAL,
    val visibleActions: List<ToolbarAction> = ToolbarLayoutConfig.defaultActions,
    val position: ToolbarPosition = ToolbarPosition(),
)

@Serializable
private data class PreSizingToolbarLayoutConfig(
    val orientation: ToolbarOrientation = ToolbarOrientation.HORIZONTAL,
    val visibleActions: List<ToolbarAction> = ToolbarLayoutConfig.defaultActions,
    val position: ToolbarPosition = ToolbarPosition(),
    val dockEdge: ToolbarDockEdge = ToolbarDockEdge.NONE,
    val dockedOffset: Float = 0.5f,
)
