package com.lavacrafter.notes.canvas.viewport

import org.junit.Assert.assertEquals
import org.junit.Test

class CanvasViewportGeometryCalculatorTest {
    @Test
    fun defaultToRealLayoutUsesFirstOfficialTopAnchoredFit() {
        val realGeometry = geometry(
            documentWidth = 1_000f,
            documentHeight = 2_000f,
            viewportWidth = 500f,
            viewportHeight = 1_000f,
            topAnchorY = 100f,
            minScale = 0.5f,
        )

        val result = CanvasViewportGeometryCalculator.initialFit(realGeometry)

        assertEquals(0.5f, result.scale, 0f)
        assertEquals(0.0, result.screenOriginDocumentX, 0.0)
        assertEquals(-200.0, result.screenOriginDocumentY, 0.0)
    }

    @Test
    fun rotationBothWaysPreservesVisibleDocumentCenter() {
        val portrait = geometry(4_000f, 4_000f, 1_000f, 2_000f, 100f, 0.5f)
        val landscape = geometry(4_000f, 4_000f, 2_000f, 1_000f, 100f, 0.25f)
        val current = PreciseViewportPosition(2f, 700.0, 900.0)
        val portraitCenter = center(current, portrait)

        val rotated = CanvasViewportGeometryCalculator.reconcile(current, portrait, landscape)
        val rotatedBack = CanvasViewportGeometryCalculator.reconcile(rotated, landscape, portrait)

        assertCenterEquals(portraitCenter, center(rotated, landscape))
        assertCenterEquals(portraitCenter, center(rotatedBack, portrait))
        assertEquals(2f, rotated.scale, 0f)
        assertEquals(2f, rotatedBack.scale, 0f)
    }

    @Test
    fun paneGrowAndShrinkPreservesVisibleDocumentCenter() {
        val narrow = geometry(4_000f, 4_000f, 1_000f, 1_500f, 100f, 0.4f)
        val wide = geometry(4_000f, 4_000f, 1_600f, 1_500f, 100f, 0.4f)
        val current = PreciseViewportPosition(1.5f, 800.0, 1_000.0)
        val originalCenter = center(current, narrow)

        val grown = CanvasViewportGeometryCalculator.reconcile(current, narrow, wide)
        val shrunk = CanvasViewportGeometryCalculator.reconcile(grown, wide, narrow)

        assertCenterEquals(originalCenter, center(grown, wide))
        assertCenterEquals(originalCenter, center(shrunk, narrow))
    }

    @Test
    fun legalUserZoomIsRetainedAcrossGeometryChange() {
        val before = geometry(4_000f, 4_000f, 1_000f, 1_500f, 100f, 0.5f)
        val after = geometry(4_000f, 5_000f, 1_200f, 1_500f, 100f, 0.75f)

        val result = CanvasViewportGeometryCalculator.reconcile(
            PreciseViewportPosition(3f, 500.0, 800.0),
            before,
            after,
        )

        assertEquals(3f, result.scale, 0f)
    }

    @Test
    fun documentGeometryChangeWithSameViewportReconcilesCenter() {
        val before = geometry(4_000f, 4_000f, 1_000f, 1_500f, 100f, 0.5f)
        val after = geometry(4_000f, 6_000f, 1_000f, 1_500f, 100f, 0.5f)
        val current = PreciseViewportPosition(2f, 500.0, 800.0)

        val result = CanvasViewportGeometryCalculator.reconcile(current, before, after)

        assertCenterEquals(center(current, before), center(result, after))
    }

    @Test
    fun zoomBelowNewMinimumIsClamped() {
        val before = geometry(4_000f, 4_000f, 1_000f, 1_500f, 100f, 0.5f)
        val after = geometry(4_000f, 4_000f, 1_000f, 1_500f, 100f, 1.25f)

        val result = CanvasViewportGeometryCalculator.reconcile(
            PreciseViewportPosition(0.75f, 500.0, 800.0),
            before,
            after,
        )

        assertEquals(1.25f, result.scale, 0f)
    }

    private fun geometry(
        documentWidth: Float,
        documentHeight: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        topAnchorY: Float,
        minScale: Float,
    ) = CanvasViewportGeometry(
        documentWidth = documentWidth,
        documentHeight = documentHeight,
        viewportWidth = viewportWidth,
        viewportHeight = viewportHeight,
        topAnchorY = topAnchorY,
        minScale = minScale,
    )

    private fun center(
        position: PreciseViewportPosition,
        geometry: CanvasViewportGeometry,
    ): Pair<Double, Double> {
        val visibleHeight = (geometry.viewportHeight - geometry.topAnchorY).coerceAtLeast(1f)
        return Pair(
            position.screenOriginDocumentX + geometry.viewportWidth / (2.0 * position.scale),
            position.screenOriginDocumentY + (geometry.topAnchorY + visibleHeight / 2f) / position.scale,
        )
    }

    private fun assertCenterEquals(expected: Pair<Double, Double>, actual: Pair<Double, Double>) {
        assertEquals(expected.first, actual.first, 0.0001)
        assertEquals(expected.second, actual.second, 0.0001)
    }
}
