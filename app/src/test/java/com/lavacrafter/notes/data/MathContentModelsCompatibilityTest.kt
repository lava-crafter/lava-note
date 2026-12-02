// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class MathContentModelsCompatibilityTest {

    @Test
    fun oldV7Bytes_decodeRuntimeDoublesAndResaveLegacyAndPreciseFields() {
        val legacyBytes = java.util.Base64.getDecoder().decode(V7_GOLDEN_BASE64)

        val decodedData = ProtoBuf.decodeFromByteArray(MathSnapshot.serializer(), legacyBytes).widgets.single()
        assertTrue(decodedData.preciseGeoObjects.isEmpty())
        assertNull(decodedData.preciseDependency)
        assertEquals(0f, decodedData.rotationDegrees, 0f)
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

    private companion object {
        // Frozen output from the v7 serializer before precise fields were introduced.
        const val V7_GOLDEN_BASE64 =
            "Ep8DCE0SFA0AACBBFQAAoEEdAADNQyUAAKBDKlgKMmNvbS5sYXZhY3JhZnRlci5ub3Rlcy5kYXRhLk1hdGhHZW9PYmplY3REYXRhLlBvaW50EiINAACASxUAAKA/HQAA4EAg1ujI+P//////AS0AAEA/MgFQKmgKOGNvbS5sYXZhY3JhZnRlci5ub3Rlcy5kYXRhLk1hdGhHZW9PYmplY3REYXRhLkxpbmVTZWdtZW50EiwNAABIwRUAADBAHQCANEIlAADHQi0AAEBAMO+br/3//////wE9AAAAP0oBbCpuCjNjb20ubGF2YWNyYWZ0ZXIubm90ZXMuZGF0YS5NYXRoR2VvT2JqZWN0RGF0YS5DaXJjbGUSNw0AAPxBFQAAPcIdAACRQSUAAABAKKzRkfn//////wE1AABgPzibr834//////8BRQAAgD5KAWNYsMDA+P//////AWDgoIH6//////8BaJCBwvv//////wGAAQCSASwIvAUQAh0ASJpEJQDgdsRlAACAS20AAIhAdQIAgEt9AAAIQfgCR/gCSIADAA=="
    }
}
