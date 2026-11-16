package com.lavacrafter.notes.math

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.math.compute.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MathLiveFunctionTest {
    @Test fun straightContoursKeepGapsAndApplyOpacityOncePerRun() {
        for (vertical in listOf(false, true)) {
            val points = listOf(8.0 to false, 16.0 to true, 24.0 to true, 72.0 to false, 88.0 to true)
                .map { (axis, connected) -> if (vertical) MathCurvePoint(32.0, axis, connected) else MathCurvePoint(axis, 32.0, connected) }
            val bitmap = android.graphics.Bitmap.createBitmap(96, 96, android.graphics.Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(android.graphics.Color.WHITE)
                MathComputedGeometry(points).draw(android.graphics.Canvas(bitmap), android.graphics.Paint().apply {
                    color = android.graphics.Color.BLUE; alpha = 128; strokeWidth = 4f
                    strokeCap = android.graphics.Paint.Cap.ROUND
                })
                fun pixel(axis: Int) = if (vertical) bitmap.getPixel(32, axis) else bitmap.getPixel(axis, 32)
                assertTrue(android.graphics.Color.red(pixel(16)) in 110..140)
                assertEquals(android.graphics.Color.WHITE, pixel(48))
            } finally { bitmap.recycle() }
        }
    }
    private fun widget(id: Long = 77) = MathWidget(id = id, bounds = RectF(0f, 0f, 100f, 100f),
        contentViewport = RectF(-2f, -2f, 2f, 2f), geoObjects = listOf(GeoObject.FunctionGraph("x", rawInput = "y=x")),
        backgroundColor = android.graphics.Color.TRANSPARENT, gridVisible = false, axisVisible = false)
    private fun result(q: MathGraphQuery) = MathFunctionResult(q, "fixture", MathFunctionStatus.READY,
        ParsedGraphInput("x", "x", GraphOrientation.Y_OF_X), List(q.sampleCount) { i ->
            val axis = q.minAxis + (q.maxAxis-q.minAxis) * i / (q.sampleCount-1)
            MathFunctionSample(axis, axis, i > 0)
        })

    @Test fun smallPanAndZoomWithinOneBucketShareOneDemand() {
        val first = functionDemands(listOf(widget()), RectF(10f, 10f, 508f, 508f), 1f)
        assertEquals(first, functionDemands(listOf(widget()), RectF(11f, 11f, 509f, 509f), 1.01f))
        assertNotEquals(first, functionDemands(listOf(widget()), RectF(70f, 1f, 568f, 499f), 1f))
        assertNotEquals(first, functionDemands(listOf(widget()), RectF(10f, 10f, 508f, 508f), 2f))
        assertTrue(first.single().query!!.sampleCount in 2..16384)
    }
    @Test fun repeatedSourceObjectsInDifferentEmbedsKeepTheirOwnVisibleGeometry() = runBlocking {
        val first = widget().copy(backgroundColor = android.graphics.Color.WHITE)
        val second = first.copy(id = 78, bounds = RectF(70f, 0f, 170f, 100f))
        val demands = functionDemands(listOf(first, second), RectF(20f, 0f, 120f, 100f), 100f)
        assertEquals(2, demands.size); assertNotEquals(demands[0].key, demands[1].key)
        assertNotEquals(demands[0].query, demands[1].query)
        val prepared = MathFunctionPreparer { result(it) }.prepareDemands(demands)
        assertNotNull(prepared.geometryFor(first, first.geoObjects[0] as GeoObject.FunctionGraph))
        assertNotNull(prepared.geometryFor(second, second.geoObjects[0] as GeoObject.FunctionGraph))
    }
    @Test fun drawingHitAndLabelReadTheSamePreparedContourOutsideTheStoredFrame() = runBlocking {
        val widget = widget()
        val graph = widget.geoObjects.single() as GeoObject.FunctionGraph
        val prepared = MathFunctionPreparer { result(it) }.prepareDemands(functionDemands(listOf(widget), RectF(-100f, -100f, 300f, 300f)))
        val point = widget.contentToDocument(Offset(4f, 4f))
        assertTrue(prepared.hitTest(widget, graph, point, 2f))
        assertNotNull(widget.hitTestGeometry(point, 2f, prepared))
        assertNull(widget.hitTestGeometry(point, 2f))
        assertNotNull(prepared.labelPoint(widget, graph, RectF(3f, 3f, 5f, 5f)))
        val changed = graph.copy(rawInput = "y=x+1")
        assertNull(prepared.geometryFor(widget, changed))
        assertFalse(prepared.hitTest(widget, changed, point, 2f))
    }
    @Test fun outputEngineMustRemainConsistentAcrossPagesWithoutFunctions() {
        val a = MathPreparedFunctions(emptyMap(), 1, "engine-a")
        val b = MathPreparedFunctions(emptyMap(), 2, "engine-b")
        val engine = consistentMathOutputEngine(consistentMathOutputEngine(null, a), MathPreparedFunctions.Empty)
        assertEquals("engine-a", engine)
        assertThrows(IllegalArgumentException::class.java) { consistentMathOutputEngine(engine, b) }
    }
    @Test fun capturedFramesDoNotFollowLaterMutableMatrixOrBoundsEdits() = runBlocking {
        val original = widget()
        val frozen = snapshotMathRenderWidgets(listOf(original)).single()
        val prepared = MathFunctionPreparer { result(it) }.prepare(listOf(frozen))
        original.transform.postTranslate(20f, 10f)
        original.bounds.offset(20f, 10f)
        val graph = frozen.geoObjects.single() as GeoObject.FunctionGraph
        assertNotNull(prepared.geometryFor(frozen, graph))
        assertNull(prepared.geometryFor(original, graph))
        assertTrue(frozen.transform.isIdentity)
        assertEquals(RectF(0f, 0f, 100f, 100f), frozen.bounds)
    }
}
