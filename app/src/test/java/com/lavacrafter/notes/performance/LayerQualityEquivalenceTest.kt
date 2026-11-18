package com.lavacrafter.notes.performance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Phase 9B record §14: [measureLayerQuality] resolves each required cell on its own through an index of the draws.
 * It must give exactly what the earlier pass of every draw over every cell gave, kept here as [reference],
 * including bit-identical areas and the same fragment-budget outcome.
 */
class LayerQualityEquivalenceTest {
    @Test fun randomLayersMatchTheDrawMajorPassExactly() {
        val random = Random(9_014)
        var applicable = 0
        var overBudget = 0
        repeat(3_000) { case ->
            val layer = if (case % 2 == 0) "ink" else "pdf"
            val required = List(random.nextInt(0, 60)) { rect(random, maxEdge = 120.0) }
            val drawn = List(random.nextInt(0, 25)) {
                QualityDrawRegion(rect(random, maxEdge = if (random.nextInt(8) == 0) 5_000.0 else 700.0),
                    rasterScale = listOf(0.5, 0.9, 0.95, 1.0, 2.0)[random.nextInt(5)],
                    vector = random.nextInt(6) == 0, contentValid = random.nextInt(10) != 0)
            }
            val limit = if (case % 5 == 0) random.nextInt(1, 80) else 4096
            val expected = reference(layer, required, drawn, 1.0, "content-bounds", fragmentLimit = limit)
            val actual = measureLayerQuality(layer, required, drawn, 1.0, "content-bounds",
                fragmentLimit = limit, normalizedRequired = true)
            assertEquals("case $case", expected, actual)
            if (actual.applicability == "applicable") applicable += 1
            if (actual.unknownReason != null) overBudget += 1
        }
        assertTrue(applicable > 1_000)
        assertTrue(overBudget > 50)
    }

    @Test fun aDrawSpanningMoreBucketsThanTheIndexKeepsIsStillAppliedInOrder() {
        val huge = QualityRect(-3e6, -3e6, 3e6, 3e6)
        val cell = QualityRect(10.0, 10.0, 20.0, 20.0)
        val drawn = listOf(QualityDrawRegion(huge, 0.5), QualityDrawRegion(QualityRect(0.0, 0.0, 15.0, 30.0), 2.0))
        val required = listOf(cell, QualityRect(4e5, 4e5, 4e5 + 3.0, 4e5 + 3.0))
        for (layer in listOf("ink", "pdf")) {
            assertEquals(reference(layer, required, drawn, 1.0, "x"),
                measureLayerQuality(layer, required, drawn, 1.0, "x", normalizedRequired = true))
        }
    }

    @Test fun candidatesAreASupersetOfTheOverlappingDrawsInDrawOrder() {
        val random = Random(7)
        val rects = List(200) { rect(random, maxEdge = 900.0) }
        val index = QualityDrawIndex(rects)
        repeat(500) {
            val query = rect(random, maxEdge = 300.0)
            val candidates = index.candidates(query).toList()
            assertEquals(candidates.sorted(), candidates)
            rects.indices.filter { rects[it].intersect(query) != null }.forEach { assertTrue(it in candidates) }
        }
    }

    private fun rect(random: Random, maxEdge: Double): QualityRect {
        val left = random.nextDouble(-2_000.0, 2_000.0)
        val top = random.nextDouble(-2_000.0, 2_000.0)
        // Snap some edges to a coarse grid so shared and touching edges occur, as tile edges do.
        fun snap(value: Double) = if (random.nextBoolean()) kotlin.math.round(value / 64.0) * 64.0 else value
        val l = snap(left)
        val t = snap(top)
        return QualityRect(l, t, snap(l + random.nextDouble(1.0, maxEdge)).coerceAtLeast(l + 1.0),
            snap(t + random.nextDouble(1.0, maxEdge)).coerceAtLeast(t + 1.0))
    }

    /** The draw-major pass as it stood before §14, unchanged apart from taking the required cells as given. */
    private fun reference(
        layer: String, required: List<QualityRect>, drawn: List<QualityDrawRegion>, liveScale: Double,
        denominator: String, fragmentLimit: Int = 4096,
    ): LayerQuality {
        fun unknown() = LayerQuality(layer, "unknown", "unknown", contentValid = false, capacity = emptyMap(),
            unknownReason = "unconfirmed-required-content-or-fragment-budget")
        if (!liveScale.isFinite() || liveScale <= 0.0 ||
            drawn.any { !it.rect.valid || !it.rasterScale.isFinite() || it.rasterScale <= 0.0 }) return unknown()
        val union = required.takeIf { it.size <= fragmentLimit && it.all { rect -> rect.valid } } ?: return unknown()
        if (union.isEmpty()) return if (drawn.any { !it.contentValid }) unknown()
            else LayerQuality(layer, "not-applicable", denominator, capacity = emptyMap())
        data class Cell(val rect: QualityRect, val quality: DisplayQuality, val vector: Boolean, val valid: Boolean)
        var cells = union.map { Cell(it, DisplayQuality.Missing, false, true) }
        for (draw in drawn) {
            val q = draw.rasterScale / liveScale
            val quality = when {
                draw.vector || q + 1e-6 >= 1.0 -> DisplayQuality.High
                q - 1e-6 > 0.9 -> DisplayQuality.NearHigh
                else -> DisplayQuality.Low
            }
            val next = ArrayList<Cell>()
            for (cell in cells) {
                val overlap = cell.rect.intersect(draw.rect)
                if (overlap == null) next += cell else {
                    next += cell.rect.subtract(draw.rect).map { cell.copy(rect = it) }
                    val compositeInk = layer == "ink" && cell.quality != DisplayQuality.Missing
                    next += Cell(
                        overlap,
                        if (compositeInk) minOf(cell.quality, quality) else quality,
                        if (compositeInk) cell.vector && draw.vector else draw.vector,
                        draw.contentValid && (!compositeInk || cell.valid),
                    )
                }
                if (next.size > fragmentLimit) return unknown()
            }
            cells = next
        }
        fun area(quality: DisplayQuality) = cells.filter { it.quality == quality && it.valid }.sumOf { it.rect.area }
        val invalid = cells.filterNot { it.valid }.sumOf { it.rect.area }
        return LayerQuality(
            layer, "applicable", denominator, union.sumOf { it.area }, area(DisplayQuality.Missing),
            area(DisplayQuality.Low), area(DisplayQuality.NearHigh), area(DisplayQuality.High),
            cells.filter { it.vector && it.valid && it.quality == DisplayQuality.High }.sumOf { it.rect.area },
            invalid, false, invalid == 0.0, emptyMap(),
        )
    }
}
