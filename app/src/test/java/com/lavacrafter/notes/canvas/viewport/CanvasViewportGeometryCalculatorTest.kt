// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.viewport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test
    fun restorePreservesViewportWhenGeometryIsUnchanged() {
        val geometry = geometry(1_000f, 2_000f, 800f, 900f, 100f, 0.8f)
        val persisted = PreciseViewportPosition(1.5f, 100.125, 250.875)

        assertEquals(persisted, CanvasViewportGeometryCalculator.restore(persisted, geometry))
    }

    @Test
    fun restoreClampsOriginAndScaleToCurrentGeometry() {
        val geometry = geometry(1_000f, 2_000f, 800f, 900f, 100f, 0.8f)
        val restored = requireNotNull(
            CanvasViewportGeometryCalculator.restore(
                PreciseViewportPosition(0.1f, -500.0, 5_000.0),
                geometry,
            )
        )

        assertEquals(0.8f, restored.scale)
        assertEquals(-0.0, restored.screenOriginDocumentX, 0.001)
        assertEquals(875.0, restored.screenOriginDocumentY, 0.001)
    }

    @Test
    fun restoreRejectsNonFinitePersistedData() {
        val geometry = geometry(1_000f, 2_000f, 800f, 900f, 100f, 0.8f)
        assertNull(
            CanvasViewportGeometryCalculator.restore(
                PreciseViewportPosition(Float.NaN, 0.0, 0.0),
                geometry,
            )
        )
        assertNull(
            CanvasViewportGeometryCalculator.restore(
                PreciseViewportPosition(1f, Double.POSITIVE_INFINITY, 0.0),
                geometry,
            )
        )
    }

    @Test
    fun initialFitIsStillValidAfterGeometryChanges() {
        val geometry = geometry(1_000f, 2_000f, 800f, 900f, 100f, 0.8f)
        val fit = CanvasViewportGeometryCalculator.initialFit(geometry)
        assertTrue(fit.scale >= geometry.minScale)
        assertTrue(fit.screenOriginDocumentY >= -geometry.topAnchorY / fit.scale)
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
