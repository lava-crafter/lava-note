package com.lavacrafter.notes.data

import com.lavacrafter.notes.math.MathMeasurementDisplayMode
import com.lavacrafter.notes.math.MathWidgetInteractionMode
import com.lavacrafter.notes.math.MathWidgetStorageRole
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

@OptIn(ExperimentalSerializationApi::class)
class MathContentModelsCompatibilityTest {

    @Test
    fun oldSnapshotWithoutStorageRole_decodesWithLegacyDefault() {
        val legacyBytes = ProtoBuf.encodeToByteArray(
            LegacyMathSnapshot.serializer(),
            LegacyMathSnapshot(
                widgets = listOf(
                    LegacyMathWidgetData(
                        id = 42L,
                        bounds = RectSnapshot(10f, 20f, 30f, 40f),
                        contentViewport = RectSnapshot(-5f, -6f, 5f, 6f),
                        transform = MatrixSnapshot.identity(),
                        geoObjects = emptyList(),
                        interactionMode = MathWidgetInteractionMode.LOCKED,
                        measurementDisplayMode = MathMeasurementDisplayMode.OFF,
                        pageIndex = 3,
                    ),
                ),
            ),
        )

        val decoded = ProtoBuf.decodeFromByteArray(MathSnapshot.serializer(), legacyBytes)

        val widget = decoded.widgets.single()
        assertEquals(42L, widget.id)
        assertEquals(3, widget.pageIndex)
        assertEquals(MathWidgetStorageRole.LEGACY, widget.storageRole)
        assertNotNull(widget.contentViewport)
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
        val interactionMode: MathWidgetInteractionMode = MathWidgetInteractionMode.DIRECT,
        val dependency: com.lavacrafter.notes.math.MathWidgetDependencySpec? = null,
        val pageIndex: Int = 0,
    )
}
