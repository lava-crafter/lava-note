package com.lavacrafter.notes.math

import android.graphics.RectF
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MathSamplingTest {
    @Test
    fun explicitDomainIsIntersectedWithExpandedViewportAndHardCapped() {
        val graph = GeoObject.FunctionGraph(
            expression = "x",
            domainStart = -1_000_000.0,
            domainEnd = 1_000_000.0,
            sampleSpacingPx = 0.001f,
        )

        val polyline = sampleFunctionGraphPolyline(graph, RectF(100f, 0f, 200f, 300f), zoom = 1f)
        val points = polyline.points
            .filter { it.x.isFinite() && it.y.isFinite() }

        assertTrue(points.size <= MAX_FUNCTION_SAMPLE_POINTS)
        val minX = points.minOf { it.x }
        val maxX = points.maxOf { it.x }
        assertTrue("key=${polyline.key} minX=$minX maxX=$maxX first=${points.take(3)} last=${points.takeLast(3)}", minX >= 64f)
        assertTrue("maxX=$maxX", maxX <= 256f)
    }

    @Test
    fun nearbyViewportAndZoomReuseImmutablePolyline() {
        val graph = GeoObject.FunctionGraph(expression = "x*x")

        val first = sampleFunctionGraphPolyline(graph, RectF(1f, 1f, 100f, 100f), zoom = 1f)
        val second = sampleFunctionGraphPolyline(graph, RectF(2f, 2f, 101f, 101f), zoom = 1.01f)

        assertSame(first, second)
        assertSame(first.points, second.points)
    }
}
