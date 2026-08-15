package com.lavacrafter.notes.ui.toolbar

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalSerializationApi::class)
class ToolbarConfigSerializationTest {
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
}

@Serializable
private data class LegacyToolbarLayoutConfig(
    val orientation: ToolbarOrientation = ToolbarOrientation.HORIZONTAL,
    val visibleActions: List<ToolbarAction> = ToolbarLayoutConfig.defaultActions,
    val position: ToolbarPosition = ToolbarPosition(),
)
