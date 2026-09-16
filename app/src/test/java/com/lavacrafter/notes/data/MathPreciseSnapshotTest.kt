package com.lavacrafter.notes.data

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.math.MathEditorRequest
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.toDependencySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MathPreciseSnapshotTest {
    @Test
    fun snapshotWritesLegacyAndPreciseRepresentations() {
        val dependency = MathEditorRequest(
            operation = MathEditorOperation.ROTATE,
            center = Offset.Zero,
            angle = 0.33333334,
            colorArgb = 0xFF7B1FA2.toInt(),
        ).toDependencySpec(44L, emptyList()).copy(
            centerX = 16_777_217.125,
            centerY = -16_777_217.875,
            angle = Math.PI / 7.0,
        )
        val snapshot = MathWidget(
            id = 8L,
            bounds = RectF(0f, 0f, 10f, 10f),
            geoObjects = listOf(
                GeoObject.Point(
                    x = 16_777_216f,
                    y = -16_777_218f,
                    preciseX = 16_777_217.125,
                    preciseY = -16_777_217.875,
                ),
            ),
            dependency = dependency,
        ).toSnapshot()

        assertNotNull(snapshot.dependency)
        assertNotNull(snapshot.preciseDependency)
        assertEquals(16_777_217.125, snapshot.preciseDependency!!.centerX, 0.0)
        assertEquals(Math.PI / 7.0, snapshot.preciseDependency!!.angle, 0.0)
        assertEquals(dependency, snapshot.toMathWidget().dependency)
        val restoredPoint = snapshot.toMathWidget().geoObjects.single() as GeoObject.Point
        assertEquals(16_777_217.125, restoredPoint.preciseX, 0.0)
        assertEquals(-16_777_217.875, restoredPoint.preciseY, 0.0)
    }

    @Test
    fun legacyFloatSnapshotStillLoads() {
        val legacy = MathWidgetData(
            id = 9L,
            bounds = RectSnapshot(0f, 0f, 10f, 10f),
            geoObjects = listOf(
                MathGeoObjectData.Point(1.25f, -2.5f, 10f, 0xFF000000.toInt(), 1f),
            ),
        )
        val point = legacy.toMathWidget().geoObjects.single() as com.lavacrafter.notes.math.GeoObject.Point
        assertEquals(1.25f, point.x, 0f)
        assertEquals(-2.5f, point.y, 0f)
    }
}
