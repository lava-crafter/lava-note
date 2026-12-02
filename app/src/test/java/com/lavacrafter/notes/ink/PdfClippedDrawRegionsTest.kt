// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import com.lavacrafter.notes.ink.pdf.PdfPageTileRect
import com.lavacrafter.notes.performance.QualityRect
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], shadows = [], manifest = Config.NONE)
class PdfClippedDrawRegionsTest {
    @Test fun fractionalLocalBoundsAtHighZoomKeepTheCompleteDeviceClip() {
        val bitmap = Bitmap.createBitmap(2560, 1600, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.scale(6.75f, 6.75f)
            val viewport = RectF(0f, 0f, 2560f / 6.75f, 1600f / 6.75f)
            val regions = pdfClippedDrawRegions(canvas, viewport, RectF(0f, 0f, 1190f, 1684f), emptyList())
            assertEquals(1, regions.size)
            assertEquals(viewport.right.toDouble(), regions.single().right, 1e-4)
            assertEquals(viewport.bottom.toDouble(), regions.single().bottom, 1e-4)
            assertTrue(com.lavacrafter.notes.ink.rasterRegionsCover(viewport.toQualityRectForTest(), regions))
        } finally { bitmap.recycle() }
    }

    private fun RectF.toQualityRectForTest() = QualityRect(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble())

    @Suppress("DEPRECATION")
    @Test fun scaledPartialClipKeepsFractionalEdgesAndRestoresDrawingTransform() {
        val bitmap = Bitmap.createBitmap(2560, 1600, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.clipRect(0f, 0f, 1280f, 1600f)
            canvas.scale(6.75f, 6.75f)
            canvas.translate(-10f, -20f)
            val before = android.graphics.Matrix().also(canvas::getMatrix)
            val regions = pdfClippedDrawRegions(canvas, RectF(10f, 20f, 1000f, 1000f),
                RectF(10f, 20f, 1200f, 1704f), emptyList())
            assertEquals(1280.0 / 6.75, regions.single().right, 1e-4)
            assertEquals(1600.0 / 6.75, regions.single().bottom, 1e-4)
            val after = android.graphics.Matrix().also(canvas::getMatrix)
            assertEquals(before, after)
            canvas.drawColor(android.graphics.Color.RED)
            assertEquals(android.graphics.Color.RED, bitmap.getPixel(1279, 1599))
            assertEquals(0, bitmap.getPixel(1280, 1599))
        } finally { bitmap.recycle() }
    }

    @Test fun rotatedOrSingularBoundsDoNotBecomeOptimisticRectangleProof() {
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.rotate(30f)
            assertNull(pdfCanvasClipBounds(canvas))
            canvas.scale(0f, 0f)
            assertNull(pdfCanvasClipBounds(canvas))
        } finally { bitmap.recycle() }
    }
    @Test fun partialCanvasClipNeverClaimsTheUndrawnHalf() {
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.clipRect(0f, 0f, 50f, 100f)
            assertEquals(listOf(QualityRect(0.0, 0.0, 50.0, 100.0)),
                pdfClippedDrawRegions(canvas, RectF(0f, 0f, 100f, 100f), RectF(0f, 0f, 100f, 100f), emptyList()))
        } finally { bitmap.recycle() }
    }

    @Test fun pageOffsetAndExcludedContributionsAreNotAcknowledged() {
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.clipRect(20f, 30f, 70f, 80f)
            assertEquals(listOf(QualityRect(10.0, 10.0, 30.0, 60.0)),
                pdfClippedDrawRegions(canvas, RectF(10f, 20f, 90f, 90f), RectF(10f, 20f, 90f, 90f),
                    listOf(PdfPageTileRect(30f, 0f, 80f, 80f))))
        } finally { bitmap.recycle() }
    }
}
