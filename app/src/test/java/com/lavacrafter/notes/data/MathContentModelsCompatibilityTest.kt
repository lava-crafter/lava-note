package com.lavacrafter.notes.data

import com.lavacrafter.notes.math.MathMeasurementDisplayMode
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.math.MathLineDefinitionMode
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class MathContentModelsCompatibilityTest {

    @Test
    fun oldV7Bytes_decodeRuntimeDoublesAndResaveLegacyAndPreciseFields() {
        val dependency = LegacyMathWidgetDependencySpec(
            groupId = 700L,
            operation = MathEditorOperation.LINE,
            centerX = 1234.25f,
            centerY = -987.5f,
            lineMode = MathLineDefinitionMode.SEGMENT,
            lineStartX = 16_777_216f,
            lineStartY = 4.25f,
            lineEndX = 16_777_220f,
            lineEndY = 8.5f,
            selectedWidgetIds = listOf(71L, 72L),
            measurementDisplayMode = MathMeasurementDisplayMode.ALWAYS_ON,
        )
        val legacyBytes = encodeLegacySnapshot(
            LegacyMathWidgetData(
                id = 77L,
                bounds = RectSnapshot(10f, 20f, 410f, 320f),
                geoObjects = listOf(
                    MathGeoObjectData.Point(
                        x = 16_777_216f,
                        y = 1.25f,
                        radius = 7f,
                        color = 0xFF123456.toInt(),
                        alpha = 0.75f,
                        label = "P",
                    ),
                    MathGeoObjectData.LineSegment(
                        startX = -12.5f,
                        startY = 2.75f,
                        endX = 45.125f,
                        endY = 99.5f,
                        strokeWidth = 3f,
                        color = 0xFFABCDEF.toInt(),
                        alpha = 0.5f,
                        label = "l",
                    ),
                    MathGeoObjectData.Circle(
                        centerX = 31.5f,
                        centerY = -47.25f,
                        radius = 18.125f,
                        strokeWidth = 2f,
                        color = 0xFF2468AC.toInt(),
                        alpha = 0.875f,
                        fillColor = 0xFF13579B.toInt(),
                        fillAlpha = 0.25f,
                        label = "c",
                    ),
                ),
                frameColor = 0xFF102030.toInt(),
                gridColor = 0xFF405060.toInt(),
                axisColor = 0xFF708090.toInt(),
                measurementDisplayMode = MathMeasurementDisplayMode.ALWAYS_ON,
                dependency = dependency,
            ),
        )

        val decodedData = ProtoBuf.decodeFromByteArray(MathSnapshot.serializer(), legacyBytes).widgets.single()
        assertTrue(decodedData.preciseGeoObjects.isEmpty())
        assertNull(decodedData.preciseDependency)
        val runtime = decodedData.toMathWidget()

        val point = runtime.geoObjects[0] as com.lavacrafter.notes.math.GeoObject.Point
        val line = runtime.geoObjects[1] as com.lavacrafter.notes.math.GeoObject.LineSegment
        val circle = runtime.geoObjects[2] as com.lavacrafter.notes.math.GeoObject.Circle
        assertEquals(16_777_216f.toDouble(), point.x, 0.0)
        assertEquals(1.25, point.y, 0.0)
        assertEquals(0xFF123456.toInt(), point.color)
        assertEquals(-12.5, line.startX, 0.0)
        assertEquals(99.5, line.endY, 0.0)
        assertEquals(0xFFABCDEF.toInt(), line.color)
        assertEquals(31.5, circle.centerX, 0.0)
        assertEquals(18.125, circle.radius, 0.0)
        assertEquals(0xFF2468AC.toInt(), circle.color)
        assertEquals(MathMeasurementDisplayMode.ALWAYS_ON, runtime.measurementDisplayMode)
        assertNotNull(runtime.dependency)
        assertEquals(1234.25, runtime.dependency!!.centerX, 0.0)
        assertEquals(16_777_216f.toDouble(), runtime.dependency!!.lineStartX!!, 0.0)

        val resaved = runtime.toSnapshot()
        assertEquals(3, resaved.geoObjects.size)
        assertEquals(3, resaved.preciseGeoObjects.size)
        assertNotNull(resaved.dependency)
        assertNotNull(resaved.preciseDependency)
        assertEquals((resaved.geoObjects[0] as MathGeoObjectData.Point).x.toDouble(),
            (resaved.preciseGeoObjects[0] as PreciseMathGeoObjectData.Point).x, 0.0)
        assertEquals(resaved.dependency!!.centerX.toDouble(), resaved.preciseDependency!!.centerX, 0.0)
    }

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
        val version: Int = 7,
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
        val dependency: LegacyMathWidgetDependencySpec? = null,
        val pageIndex: Int = 0,
    )

    @Serializable
    private enum class LegacyMathWidgetInteractionMode {
        DIRECT,
        LOCKED,
        FUNCTION,
    }
}
