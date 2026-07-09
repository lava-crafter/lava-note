package com.lavacrafter.notes.data

import com.lavacrafter.notes.math.MathMeasurementDisplayMode
import com.lavacrafter.notes.math.MathWidgetInteractionMode
import com.lavacrafter.notes.math.MathWidgetStorageRole
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalSerializationApi::class)
class MathContentModelsCompatibilityTest {

    @Test
    fun oldSnapshotWithoutStorageRole_decodesWithLegacyDefault() {
        val legacyBytes = encodeLegacySnapshot(
            LegacyMathWidgetData(
                id = 42L,
                bounds = RectSnapshot(10f, 20f, 30f, 40f),
                contentViewport = RectSnapshot(-5f, -6f, 5f, 6f),
                transform = MatrixSnapshot.identity(),
                geoObjects = emptyList(),
                interactionMode = LegacyMathWidgetInteractionMode.LOCKED,
                measurementDisplayMode = MathMeasurementDisplayMode.OFF,
                pageIndex = 3,
            ),
        )

        val decoded = ProtoBuf.decodeFromByteArray(MathSnapshot.serializer(), legacyBytes)

        val widget = decoded.widgets.single()
        assertEquals(42L, widget.id)
        assertEquals(3, widget.pageIndex)
        assertEquals(MathWidgetStorageRole.LEGACY, widget.storageRole)
        assertEquals(MathWidgetInteractionMode.LOCKED, widget.interactionMode)
        assertNotNull(widget.contentViewport)
        assertNull(widget.embedSourceWorkspacePageIndex)
        assertTrue(widget.embedSourceWidgetIds.isEmpty())
    }

    @Test
    fun oldSnapshotInteractionModeOrdinals_decodeToSameModes() {
        val legacyBytes = encodeLegacySnapshot(
            LegacyMathWidgetData(
                id = 101L,
                bounds = RectSnapshot(0f, 0f, 100f, 100f),
                interactionMode = LegacyMathWidgetInteractionMode.LOCKED,
            ),
            LegacyMathWidgetData(
                id = 102L,
                bounds = RectSnapshot(0f, 0f, 100f, 100f),
                interactionMode = LegacyMathWidgetInteractionMode.FUNCTION,
            ),
        )

        val decoded = ProtoBuf.decodeFromByteArray(MathSnapshot.serializer(), legacyBytes)

        assertEquals(MathWidgetInteractionMode.LOCKED, decoded.widgets[0].interactionMode)
        assertEquals(MathWidgetInteractionMode.FUNCTION, decoded.widgets[1].interactionMode)
    }

    private fun encodeLegacySnapshot(vararg widgets: LegacyMathWidgetData): ByteArray {
        return ProtoBuf.encodeToByteArray(
            LegacyMathSnapshot.serializer(),
            LegacyMathSnapshot(widgets = widgets.toList()),
        )
    }

    @Serializable
    private data class LegacyMathSnapshot(
        val version: Int = 5,
        val widgets: List<LegacyMathWidgetData> = emptyList(),
    )

    @Serializable
    private data class LegacyMathWidgetData(
        val id: Long = 0L,
        val bounds: RectSnapshot,
        val contentViewport: RectSnapshot? = null,
        val transform: MatrixSnapshot = MatrixSnapshot.identity(),
        val geoObjects: List<MathGeoObjectData> = emptyList(),
        val gridVisible: Boolean = true,
        val axisVisible: Boolean = true,
        val gridSpacingPx: Float = 48f,
        val gridSubdivisions: Int = 4,
        val backgroundColor: Int = android.graphics.Color.WHITE,
        val frameColor: Int = 0xFF90A4AE.toInt(),
        val gridColor: Int = 0xFFD7DCE1.toInt(),
        val axisColor: Int = android.graphics.Color.BLACK,
        val label: String? = null,
        val showMeasurements: Boolean = true,
        val measurementDisplayMode: MathMeasurementDisplayMode = MathMeasurementDisplayMode.HOVER_TAP_ONLY,
        val interactionMode: LegacyMathWidgetInteractionMode = LegacyMathWidgetInteractionMode.DIRECT,
        val dependency: com.lavacrafter.notes.math.MathWidgetDependencySpec? = null,
        val pageIndex: Int = 0,
    )

    @Serializable
    private enum class LegacyMathWidgetInteractionMode {
        DIRECT,
        LOCKED,
        FUNCTION,
    }
}
